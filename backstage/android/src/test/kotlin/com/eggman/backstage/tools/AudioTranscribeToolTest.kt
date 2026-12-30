package com.eggman.backstage.tools

import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.media.SpeechEngine
import com.eggman.backstage.voice.VoskModel
import com.eggman.backstage.voice.VoskModelCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AudioTranscribeToolTest {
    @get:Rule val folder = TemporaryFolder()
    private val files by lazy { AgentFiles(folder.root, null).also { it.save("talk.mp4", "x".byteInputStream()) } }
    private var models = VoskModelCatalog.models.take(2)
    private var opened: VoskModel? = null
    private var closed = 0
    /** One second of sound is one passage. */
    private var passage: (Int) -> String = { "word $it" }

    private val engine = object : SpeechEngine {
        override fun installed() = models
        override fun open(model: VoskModel): SpeechEngine.Listener {
            opened = model
            var n = 0
            return object : SpeechEngine.Listener {
                override fun hear(pcm: ByteArray) = passage(n++)
                override fun finish() = "the end"
                override fun close() { closed++ }
            }
        }
    }
    private fun tool(decode: (File, Long, (ByteArray) -> Unit) -> Boolean) = AudioTranscribeTool({ engine }, { files }, decode)
    private fun seconds(n: Int, more: Boolean = false): (File, Long, (ByteArray) -> Unit) -> Boolean = { _, _, pcm -> repeat(n) { pcm(ByteArray(32_000)) }; more }
    private fun run(tool: Tool, args: String = """{"name":"talk.mp4"}""") = runBlocking { ToolRegistry(listOf(tool)).execute(TestToolContext(), tool.name, JSONObject(args)) }

    @Test fun writesTheTextWithTimesToAFile() {
        val r = run(tool(seconds(2)))
        assertFalse(r.text, r.isError)
        assertEquals("[0:00] word 0\n[0:01] word 1\n[0:02] the end", files.get("talk.mp4.txt").readText())
        assertTrue(r.text.contains("“talk.mp4”, 0:02, English (US)") && r.text.contains("[0:01] word 1"))
        assertEquals(1, closed)
    }

    @Test fun longTextIsShownInPartAndSavedInFull() {
        passage = { "a".repeat(1_000) }
        val r = run(tool(seconds(100, more = true)))
        assertTrue(r.text.length < MediaToolSupport.MAX_TEXT)
        assertTrue(r.text.contains("Only the first part") && r.text.contains("Only the first two hours"))
        assertTrue(files.get("talk.mp4.txt").length() > 100_000)
    }

    @Test fun modelFollowsTheLanguage() {
        run(tool(seconds(1)), """{"name":"talk.mp4","language":"de-DE"}""")
        assertEquals("Deutsch", opened?.language)
        assertEquals(listOf("en", "de", "fr", "es", "it"), VoskModelCatalog.models.map(AudioTranscribeTool::code))
        val r = run(tool(seconds(1)), """{"name":"talk.mp4","language":"fr"}""")
        assertTrue(r.isError && r.text.contains("Installed: en, de") && r.text.contains("Voice → Speech model"))
        models = emptyList()
        assertTrue(run(tool(seconds(1))).text.contains("Voice → Speech model"))
    }

    @Test fun unreadableFilesAndSilence() {
        assertEquals("no sound", run(tool { _, _, _ -> throw IOException("no sound") }).text)
        assertTrue(run(tool(seconds(1)), """{"name":"../talk.mp4"}""").isError)
        assertEquals(1, closed)
        assertTrue(run(tool(seconds(1))).text.isNotEmpty())
    }

    @Test fun cancellingStopsAndFreesTheModel() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val endless = tool { _, _, pcm -> while (true) { pcm(ByteArray(320)); started.complete(Unit); Thread.sleep(1) }; @Suppress("UNREACHABLE_CODE") false }
        val job = launch(Dispatchers.Default) { endless.run(TestToolContext(), Args(JSONObject("""{"name":"talk.mp4"}"""))) }
        started.await()
        assertTrue(run(tool(seconds(1))).text.contains("Another transcription"))
        job.cancelAndJoin()
        assertEquals(1, closed)
        assertFalse(File(files.folder, "talk.mp4.txt").exists())
        assertFalse(run(tool(seconds(1))).isError)
    }
}
