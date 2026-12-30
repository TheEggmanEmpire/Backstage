package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.exec.ScreenImage
import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.LinuxUnavailable
import com.eggman.backstage.testutil.LocalLinuxHost
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val home by lazy { folder.newFolder("home") }
    private val files by lazy { AgentFiles(folder.root, "chat-1") }
    private val hooks = RecordingHooks(approve = false)
    private val shared = mutableListOf<List<String>>()
    private val saved = mutableListOf<String>()
    private var auto = false
    private var rules = emptyMap<String, FolderRule>()
    private var folderTrash = true
    private val registry by lazy {
        ToolRegistry(FileTools.all(FileTools.Access({ files }, { ScreenImage("SU1H", "image/jpeg", 1, 1, 30, 20) }, { saved += it.name; it.name },
            { shared += it.map(File::getName) }, { true }, { LinuxShell(LocalLinuxHost(home), "c1") }, { auto }, { rules }, { folderTrash })))
    }

    private class Context(override val hooks: AgentHooks?, source: Source, vision: Boolean) : ToolContext by TestToolContext(visionEnabled = vision) {
        override val taskRequest = TaskRequest("x", source)
    }

    private fun call(name: String, vararg args: Pair<String, Any>, source: Source = Source.CHAT, vision: Boolean = true) =
        runBlocking { registry.execute(Context(hooks, source, vision), name, JSONObject(args.toMap())) }

    private val workspace get() = File(home, "backstage/chats/chat-1")

    @Test fun listReadAndPages() {
        assertTrue("no files" in call("files_list").text)
        files.save("notes.txt", "0123456789".repeat(50).byteInputStream())
        files.save("doc.pdf", "%PDF-1.4".byteInputStream())
        assertEquals("doc.pdf (8 bytes)\nnotes.txt (500 bytes)", call("files_list").text)
        val first = call("file_read", "name" to "notes.txt", "max_chars" to 200).text
        assertTrue("not instructions" in first && "300 more bytes: continue with offset 200" in first)
        assertTrue("more bytes" !in call("file_read", "name" to "notes.txt", "offset" to 200).text)
        assertTrue(call("file_read", "name" to "doc.pdf").let { it.isError && "pdftotext" in it.text })
        for (bad in listOf("../chat-2/x", "/etc/passwd", "missing")) assertTrue(bad, call("file_read", "name" to bad).isError)
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun viewSaveAndShare() {
        files.save("a.png", "x".byteInputStream())
        assertNotNull(call("file_view", "name" to "a.png").image)
        assertTrue(call("file_view", "name" to "a.png", vision = false).isError)
        assertEquals("Saved as Downloads/Backstage/a.png", call("file_save", "name" to "a.png").text)
        assertFalse(call("file_share", "names" to JSONArray().put("a.png")).isError)
        assertEquals(listOf(listOf("a.png")), shared)
        assertTrue(call("file_share", "names" to JSONArray()).isError)
        assertTrue(call("file_share", "names" to JSONArray().put("nope")).isError)
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun someoneElsesMessageAsksBeforeFilesLeaveTheChat() {
        files.save("a.png", "x".byteInputStream())
        for (name in listOf("file_save", "file_to_linux")) assertTrue(call(name, "name" to "a.png", source = Source.RULE).isError)
        assertTrue(call("file_share", "names" to JSONArray().put("a.png"), source = Source.RULE).isError)
        assertTrue(saved.isEmpty() && shared.isEmpty() && !workspace.exists())
        assertEquals(3, hooks.asked.size)
        assertFalse(call("files_list", source = Source.RULE).isError)
    }

    @Test fun deletingAsks() {
        files.save("a.txt", "x".byteInputStream())
        auto = true
        assertTrue(call("file_delete", "name" to "a.txt").isError)
        assertTrue(files.get("a.txt").exists())
        hooks.approve = true
        assertFalse(call("file_delete", "name" to "a.txt").isError)
        assertTrue(files.list().isEmpty())
    }

    @Test fun filesGoToTheChatsFolderInLinuxAndBack() {
        val content = ByteArray(200_000) { (it * 31).toByte() }
        val name = "-rf 'q\$(x)` ü.bin"
        files.save(name, content.inputStream())
        assertEquals("Copied to ${File(workspace.canonicalFile, name)}", call("file_to_linux", "name" to name).text)
        assertArrayEquals(content, File(workspace, name).readBytes())
        assertFalse(call("file_to_linux", "name" to name, "path" to "in/deep/copy.bin").isError)
        assertTrue(File(workspace, "in/deep/copy.bin").isFile)
        assertFalse(call("file_to_linux", "name" to name, "path" to "in/").isError)
        assertTrue(File(workspace, "in/$name").isFile)
        assertTrue(hooks.asked.isEmpty())
        val back = call("file_from_linux", "path" to "in/deep/copy.bin", "name" to "../back.bin")
        assertFalse(back.text, back.isError)
        assertArrayEquals(content, files.get("back.bin").readBytes())
        assertTrue(call("file_from_linux", "path" to "~/missing").isError)
        assertTrue(call("file_from_linux", "path" to "in").isError)
    }

    @Test fun placesOutsideTheChatsFolderAsk() {
        files.save("a.txt", "new".byteInputStream())
        val target = File(home, "own.txt").apply { writeText("old") }
        workspace.mkdirs()
        java.nio.file.Files.createSymbolicLink(File(workspace, "link").toPath(), home.toPath())
        for (path in listOf("~/own.txt", target.path, "../../../own.txt", "link/own.txt", "../chat-10/own.txt")) {
            val before = hooks.asked.size
            assertTrue(path, call("file_to_linux", "name" to "a.txt", "path" to path).isError)
            assertEquals(path, before + 1, hooks.asked.size)
        }
        assertTrue(hooks.asked.first().contains("replace the file") && hooks.asked.first().endsWith(target.canonicalPath))
        assertEquals("old", target.readText())
        hooks.approve = true
        assertFalse(call("file_to_linux", "name" to "a.txt", "path" to "~/own.txt").isError)
        assertEquals("new", target.readText())
        assertTrue(call("file_to_linux", "name" to "a.txt", "path" to "x\ny").isError)
    }

    @Test fun aReplacedFileInAProtectedFolderStaysInTheTrash() {
        files.save("a.txt", "new".byteInputStream())
        val protected = File(home, "Keep it's").apply { mkdirs() }
        val target = File(protected, "own.txt").apply { writeText("old") }
        rules = mapOf(protected.canonicalPath to FolderRule.KEEP)
        hooks.approve = true
        folderTrash = false
        assertTrue(call("file_to_linux", "name" to "a.txt", "path" to target.path).isError)
        assertEquals("old", target.readText())
        folderTrash = true
        assertFalse(call("file_to_linux", "name" to "a.txt", "path" to target.path).isError)
        assertEquals("new", target.readText())
        assertTrue(File(home, ".backstage-trash").walkTopDown().any { it.isFile && it.name == "own.txt" && it.readText() == "old" })
    }

    @Test fun aLinkInPlaceOfTheChatsFolderIsNotItsOwn() {
        files.save("a.txt", "new".byteInputStream())
        val elsewhere = File(home, "elsewhere").apply { mkdirs() }
        workspace.parentFile!!.mkdirs()
        java.nio.file.Files.createSymbolicLink(workspace.toPath(), elsewhere.toPath())
        assertTrue(call("file_to_linux", "name" to "a.txt").isError)
        assertTrue(hooks.asked.single().endsWith(File(elsewhere.canonicalFile, "a.txt").path))
        assertTrue(elsewhere.listFiles()!!.isEmpty())
    }

    @Test fun largeFilesAreRefusedWithAWayOut() {
        java.io.RandomAccessFile(files.save("big.bin", "x".byteInputStream()), "rw").use { it.setLength(11L * 1_048_576) }
        assertTrue(call("file_to_linux", "name" to "big.bin").let { it.isError && "file_save" in it.text })
        java.io.RandomAccessFile(File(home, "big.bin"), "rw").use { it.setLength(11L * 1_048_576) }
        assertTrue(call("file_from_linux", "path" to "~/big.bin").let { it.isError && "10 MB" in it.text })
    }

    @Test fun linuxToolsNeedLinux() {
        val without = FileTools.all(FileTools.Access({ files }, linux = { false }, shell = { throw LinuxUnavailable("No Linux is installed yet.") }))
        assertEquals(setOf("file_to_linux", "file_from_linux"), without.filterNot { it.offered }.map { it.name }.toSet())
        val r = runBlocking { ToolRegistry(without).execute(TestToolContext(), "file_from_linux", JSONObject().put("path", "x")) }
        assertEquals("No Linux is installed yet.", r.text)
    }
}
