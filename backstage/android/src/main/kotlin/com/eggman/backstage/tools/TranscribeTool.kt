package com.eggman.backstage.tools

import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.media.SpeechDecoder
import com.eggman.backstage.media.SpeechEngine
import com.eggman.backstage.media.SpeechPcm
import com.eggman.backstage.media.Transcript
import com.eggman.backstage.voice.VoskModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.util.Locale

class AudioTranscribeTool(
    private val engine: () -> SpeechEngine?,
    private val files: (ToolContext) -> AgentFiles,
    private val decode: (File, Long, (ByteArray) -> Unit) -> Boolean = SpeechDecoder::decode,
) : Tool {
    override val name = "audio_transcribe"
    override val description = "Write down what is said in an audio or video file, on the phone itself: nothing is sent anywhere. Long recordings take a while " +
        "(up to two hours of sound). The whole text is saved as a .txt file in this chat's files."
    override val schema = Schema.obj(
        "name" to Schema.str("File of this chat (files_list)"),
        "language" to Schema.str("Spoken language as a code such as en, de, fr, es or it. Default: the speech model chosen in Settings"),
        required = listOf("name"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    /** Only adds a file to the chat's own folder. */
    override val guarded = true
    override val offered: Boolean get() = runCatching { engine() != null }.getOrDefault(false)

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val speech = engine() ?: return ToolResult.error("Speech recognition is not available here.")
        val file = args.string("name")
        val language = args.optString("language")?.trim()?.lowercase(Locale.ROOT)
        return MediaToolSupport.io {
            val folder = files(ctx)
            val source = folder.get(file)
            val installed = speech.installed()
            val model = (if (language == null) installed.firstOrNull() else installed.firstOrNull { code(it) == language.substringBefore('-') })
                ?: return@io ToolResult.error("There is no speech model${language?.let { " for “${it.take(20)}”" }.orEmpty()} on the phone. The user can download one in Settings → Voice → Speech model." +
                    if (installed.isEmpty()) "" else " Installed: ${installed.joinToString { code(it) }}.")
            if (!busy.tryLock()) return@io ToolResult.error("Another transcription is running. Try again when it is done.")
            try {
                val job = currentCoroutineContext()
                val transcript = Transcript()
                var heardMs = 0L
                var startMs = 0L
                val more = speech.open(model).use { listener ->
                    val more = decode(source, MAX_MS) { pcm ->
                        job.ensureActive()
                        val text = listener.hear(pcm)
                        heardMs += pcm.size * 1000L / (SpeechPcm.RATE * 2)
                        if (text != null) { transcript.add(startMs, text); startMs = heardMs }
                    }
                    transcript.add(startMs, listener.finish())
                    more
                }
                if (transcript.empty) return@io ToolResult("No words were recognised in “${source.name}” (${Transcript.time(heardMs)}, ${model.language}). It may be another language.")
                val text = transcript.toString()
                val saved = folder.save("${source.name}.txt", text.byteInputStream())
                val shown = Transcript.cut(text, SHOWN)
                ToolResult("“${source.name}”, ${Transcript.time(heardMs)}, ${model.language}. Saved as “${saved.name}”." +
                    (if (more) " Only the first two hours were transcribed." else "") +
                    (if (shown.length < text.length) " Only the first part is shown here; the file has all of it." else "") + "\n\n" + shown)
            } finally {
                busy.unlock()
            }
        }
    }

    companion object {
        const val MAX_MS = 2 * 3_600_000L
        private const val SHOWN = 28_000
        /** A speech model needs a few hundred megabytes of memory. */
        private val busy = Mutex()

        /** “de” for vosk-model-small-de-0.15. */
        internal fun code(model: VoskModel): String = model.id.substringAfter("-small-").substringBefore('-')
    }
}
