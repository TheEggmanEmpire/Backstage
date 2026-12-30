package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.data.Computer
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.testutil.FakeSsh
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComputerToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val fake by lazy { FakeSsh(folder.root) }
    private val settings = Settings(MemoryStore())
    private val access = ComputerAccess({ settings }, { fake.host })
    private val shell = ComputerShellTool(access)
    private val read = ComputerReadFileTool(access)
    private val write = ComputerWriteFileTool(access)
    private val hooks = RecordingHooks()
    private val mac = Computer("a1", "My Mac", "mac.local", "me", password = "topsecret", knownHosts = "mac.local ssh-ed25519 AAAA")

    @Before fun start() {
        assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())
        settings.computers = listOf(mac)
    }

    private fun args(vararg a: Pair<String, Any>) = Args(JSONObject(mapOf("computer" to "my mac") + a))
    private fun run(tool: Tool, hooks: AgentHooks?, vararg a: Pair<String, Any>, request: TaskRequest? = null) = runBlocking {
        val base = TestToolContext(hooks = hooks)
        tool.run(object : ToolContext by base { override val taskRequest = request }, args(*a))
    }

    @Test fun theQuestionShowsTheWholeCommandAndTheComputer() {
        val command = "echo one\n" + "echo x;".repeat(300)
        val r = run(shell, hooks, "command" to command)
        assertFalse(r.text, r.isError)
        assertTrue(r.text.startsWith("Exit code 0\none\n"))
        assertEquals("confirm:Run this command on “My Mac” (me@mac.local)?\n\n$command", hooks.asked.single())
    }

    @Test fun withoutApprovalNothingRuns() {
        for (refused in listOf(run(shell, RecordingHooks(approve = false), "command" to "id"), run(shell, null, "command" to "id"),
            run(read, RecordingHooks(approve = false), "path" to "x"), run(write, RecordingHooks(approve = false), "path" to "x", "content" to "y"))) assertTrue(refused.isError)
        assertTrue(fake.local.scripts.isEmpty())
    }

    @Test fun autoSkipsTheQuestionExceptInTasksOfSomeoneElse() {
        settings.computersAutoApprove = true
        assertFalse(run(shell, null, "command" to "true").isError)
        run(shell, hooks, "command" to "true", request = TaskRequest("x", Source.RULE))
        assertEquals(1, hooks.asked.size)
        for (tool in listOf(shell, read, write, ComputersListTool(access))) assertTrue(tool.guarded)
    }

    @Test fun hostileOrOversizedArgumentsAreRefusedBeforeTheQuestion() {
        val bad = listOf<Pair<Tool, Array<Pair<String, Any>>>>(
            shell to arrayOf("command" to " "), shell to arrayOf("command" to "x".repeat(4_001)), shell to arrayOf("command" to "a\u0000b"),
            shell to arrayOf("command" to "echo \u202Egnp"), shell to arrayOf("command" to "echo \u001b[2K"), shell to arrayOf("command" to "id", "computer" to "nobody"),
            read to arrayOf("path" to "a\nb"), read to arrayOf("path" to "x".repeat(1_001)), read to arrayOf("path" to "x", "offset" to -1), read to arrayOf("path" to "x", "linux_path" to "rel"),
            write to arrayOf("path" to "x"), write to arrayOf("path" to "x", "content" to "a", "linux_path" to "/b"),
        )
        for ((tool, a) in bad) assertThrows(ToolArgumentException::class.java) { run(tool, hooks, *a) }
        settings.computers = listOf(mac.copy(windows = true))
        assertThrows(ToolArgumentException::class.java) { run(shell, hooks, "command" to "x".repeat(3_900)) }
        settings.computers = listOf(mac, mac.copy(id = "a2"))
        assertThrows(ToolArgumentException::class.java) { run(shell, hooks, "command" to "id") }
        assertTrue(hooks.asked.isEmpty())
        assertFalse(run(shell, hooks, "command" to "id", "computer" to "a2").isError)
    }

    @Test fun textsAreWrittenAndReadInParts() {
        assertFalse(run(write, hooks, "path" to "~/notes/a.txt", "content" to "").isError)
        val text = "ü".repeat(20_000)
        val w = run(write, hooks, "path" to "~/notes/a.txt", "content" to text)
        assertEquals("Wrote 40000 bytes to ~/notes/a.txt on My Mac.", w.text)
        assertTrue("Only its first 3000 characters are shown" in hooks.asked.last())
        assertEquals(text, File(fake.remoteHome, "notes/a.txt").readText())
        File(fake.remoteHome, "odd.txt").writeText("x$text")
        val first = run(read, hooks, "path" to "odd.txt").text
        assertTrue(first.takeLast(120), first.endsWith("read on with offset 29999 ...]"))
        assertFalse('\uFFFD' in first)
        assertEquals("x$text", first.substringBefore("\n[...") + run(read, hooks, "path" to "odd.txt", "offset" to 29_999).text)
    }

    @Test fun filesAreCopiedBetweenLinuxAndTheComputer() {
        val data = ByteArray(200_000) { it.toByte() }
        val source = File(folder.root, "in linux.bin").apply { writeBytes(data) }
        assertFalse(run(write, hooks, "path" to "copy.bin", "linux_path" to source.path).isError)
        assertTrue(source.path in hooks.asked.last() && "copy.bin" in hooks.asked.last())
        val target = File(folder.root, "back/copy.bin")
        assertTrue(run(read, hooks, "path" to "copy.bin").let { it.isError && "not a text file" in it.text })
        assertFalse(run(read, hooks, "path" to "copy.bin", "linux_path" to target.path).isError)
        assertTrue(target.path in hooks.asked.last())
        assertTrue(data.contentEquals(target.readBytes()))
        assertTrue(run(write, hooks, "path" to "x", "linux_path" to "/does/not/exist").isError)
    }

    @Test fun aCopyKeepsWhatItReplacesInAProtectedFolder() {
        val source = File(folder.root, "source").apply { writeText("new") }
        assertFalse(run(write, hooks, "path" to "copy.txt", "linux_path" to source.path).isError)
        val target = File(folder.root, "Keep/own.txt").apply { parentFile!!.mkdirs(); writeText("old") }
        settings.folderRules = mapOf(target.parentFile!!.canonicalPath to com.eggman.backstage.data.FolderRule.KEEP)
        settings.folderTrash = false
        assertTrue(run(read, hooks, "path" to "copy.txt", "linux_path" to target.path).isError)
        assertEquals("old", target.readText())
        settings.folderTrash = true
        assertFalse(run(read, hooks, "path" to "copy.txt", "linux_path" to target.path).isError)
        assertEquals("new", target.readText())
        assertTrue(File(folder.root, ".backstage-trash").walkTopDown().any { it.isFile && it.name == "own.txt" && it.readText() == "old" })
    }

    @Test fun aChangedKeyIsAClearErrorTheAgentCannotAccept() {
        fake.failWith("Host key verification failed.")
        val r = run(shell, hooks, "command" to "id")
        assertTrue(r.isError)
        assertTrue(r.text, "Only the user can check and confirm the key" in r.text)
        assertEquals(1, hooks.asked.size)
    }

    @Test fun installingTheClientIsAskedForEvenWithAuto() {
        settings.computersAutoApprove = true
        fake.installed = false
        val no = RecordingHooks(approve = false)
        assertTrue(run(shell, no, "command" to "id").isError)
        assertTrue(no.asked.single(), "Install the OpenSSH client" in no.asked.single())
        val r = run(shell, hooks, "command" to "id")
        assertTrue(r.text, r.isError && "No known package manager" in r.text)
    }

    @Test fun offeredOnlyWithAnEnabledComputerAndLinux() {
        assertTrue(shell.offered)
        settings.linuxTools = false
        assertFalse(shell.offered)
        settings.linuxTools = true
        settings.computers = listOf(mac.copy(enabled = false))
        assertFalse(shell.offered)
        settings.computers = listOf(mac)
        assertFalse(ComputerShellTool(ComputerAccess({ settings }, { null })).offered)
        assertTrue(ComputerTools.all().none { it.offered })
        assertEquals(4, ToolRegistry.default().tools.count { it.name.startsWith("computer") })
    }

    @Test fun theListShowsNoSecrets() {
        val text = run(ComputersListTool(access), null).text
        assertTrue("My Mac" in text && "mac.local" in text)
        assertFalse("topsecret" in text || "AAAA" in text)
    }
}
