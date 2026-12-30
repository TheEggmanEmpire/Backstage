package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.exec.ScreenImage
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.linux.LinuxJobs
import com.eggman.backstage.testutil.LinuxRig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.nio.file.Files

class LinuxToolsTest {
    @get:Rule val folder = TemporaryFolder()
    /** A command that never starts must fail its test instead of holding up all others. */
    @get:Rule val limit: Timeout = Timeout.seconds(120)
    private val rig by lazy { LinuxRig(folder.newFolder("home")) }
    private val hooks = RecordingHooks()
    private val ctx = LinuxRig.context(hooks)

    @Before fun linuxOnly() = LinuxRig.assumeLinux()
    @After fun endJobs() = runBlocking { LinuxJobs.shared.stopAll("chat-1"); LinuxJobs.shared.stopAll("chat-2") }

    private fun outside(name: String, text: String = "secret") = File(folder.root, name).apply { writeText(text) }

    @Test fun shellAsksWithTheWholeCommandAndRunsInTheWorkspace() = runBlocking {
        val command = "pwd; printf '%s|' \"a b\" 'it'\\''s' -n \"ü\n\$((1+1))\"; exit 3"
        val r = rig.call(ctx, "linux_shell", "command" to command)
        assertTrue(hooks.asked.single(), hooks.asked.single().endsWith("Run in Linux?\n\n$command"))
        assertEquals("Exit code 3\n${rig.chat.path}\na b|it's|-n|ü\n2|", r.text)
        assertTrue(r.isError)
        assertEquals(3, r.data!!.getInt("exit_code"))
    }

    @Test fun aRefusedCommandDoesNotRun() = runBlocking {
        hooks.approve = false
        val r = rig.call(ctx, "linux_shell", "command" to "touch ran")
        assertTrue(r.isError && "did not approve" in r.text)
        assertFalse(File(rig.chat, "ran").exists())
    }

    @Test fun hiddenCharactersAreWrittenOutInTheQuestion() = runBlocking {
        rig.call(ctx, "linux_shell", "command" to "echo a\u202eb\u200b\u001b[2K\r")
        assertTrue(hooks.asked.single(), hooks.asked.single().contains("echo a‹U+202E›b‹U+200B›‹U+001B›[2K‹U+000D›"))
    }

    @Test fun autoRunsWithoutAQuestionExceptInTasksOfStrangers() = runBlocking {
        rig.settings = rig.settings.copy(autoApprove = true)
        assertFalse(rig.call(ctx, "linux_shell", "command" to "true").isError)
        assertFalse(rig.call(LinuxRig.context(hooks = null), "linux_shell", "command" to "true").isError)
        assertEquals(0, hooks.asked.size)
        rig.call(LinuxRig.context(hooks, source = Source.RULE), "linux_shell", "command" to "true")
        assertEquals(1, hooks.asked.size)
    }

    @Test fun directCallsWithoutAnApproverAreRefused() = runBlocking {
        assertTrue(rig.call(LinuxRig.context(hooks = null), "linux_shell", "command" to "true").text.startsWith("Refused"))
    }

    @Test fun commandsTooLongToShowAreRefused() = runBlocking {
        rig.settings = rig.settings.copy(autoApprove = true)
        val r = rig.call(ctx, "linux_shell", "command" to "x".repeat(LinuxShellTool.MAX_COMMAND + 1))
        assertTrue(r.isError && "too long to show" in r.text)
        assertTrue(rig.call(ctx, "linux_shell", "command" to " ").isError)
    }

    @Test fun linuxAsShellUserSaysSoAndProtectsAccessibilitySettings() = runBlocking {
        val shellUser = LinuxRig(rig.home, privileged = true)
        val first = shellUser.call(ctx, "linux_shell", "command" to "true")
        if (com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION) {
            assertTrue(first.isError && hooks.asked.isEmpty())
            assertFalse(shellUser.registry.tools.any { it.offered })
            return@runBlocking
        }
        assertTrue(hooks.asked.single().contains("as Android's shell user"))
        shellUser.settings = shellUser.settings.copy(autoApprove = true)
        val r = shellUser.call(ctx, "linux_shell", "command" to "settings put secure enabled_accessibility_services x/.Y")
        assertTrue(r.isError && "Accessibility settings" in r.text)
    }

    @Test fun aTimeoutKeepsTheOutput() = runBlocking {
        val r = rig.call(ctx, "linux_shell", "command" to "echo begun; sleep 20", "timeout_seconds" to 1)
        assertTrue(r.isError && r.text.startsWith("Ended after 1 seconds") && r.text.endsWith("begun"))
    }

    @Test fun cancellingTheCallEndsTheCommand() = runBlocking {
        val call = async(Dispatchers.IO) { rig.call(ctx, "linux_shell", "command" to "touch begun; sleep 2; touch late") }
        while (!File(rig.chat, "begun").exists()) delay(20)
        call.cancelAndJoin()
        delay(2_300)
        assertFalse(File(rig.chat, "late").exists())
    }

    @Test fun filesInTheWorkspaceNeedNoQuestion() = runBlocking {
        val text = "one\n  zwei ü \"q\" \$x\n\nlast"
        assertFalse(rig.call(ctx, "linux_write_file", "path" to "a dir/-it's.txt", "content" to text).isError)
        assertEquals(text, File(rig.chat, "a dir/-it's.txt").readText())
        assertEquals("     1\tone\n     2\t  zwei ü \"q\" \$x\n     3\t\n     4\tlast", rig.call(ctx, "linux_read_file", "path" to "a dir/-it's.txt").text)
        assertEquals("  zwei ü \"q\" \$x\n[Lines 2 to 2 of 4. Go on with offset=3.]",
            rig.call(ctx, "linux_read_file", "path" to "a dir/-it's.txt", "offset" to 2, "limit" to 1, "line_numbers" to false).text)
        assertFalse(rig.call(ctx, "linux_write_file", "path" to "empty", "content" to "").isError)
        assertEquals(0L, File(rig.chat, "empty").length())
        assertFalse(rig.call(ctx, "linux_write_file", "path" to "~/backstage/shared/x", "content" to "x").isError)
        assertEquals(0, hooks.asked.size)
    }

    @Test fun placesOutsideTheWorkspaceAsk() = runBlocking {
        val secret = outside("secret.txt")
        rig.call(ctx, "linux_list_files")
        Files.createSymbolicLink(File(rig.chat, "link").toPath(), secret.toPath())
        hooks.approve = false
        for (path in listOf(secret.path, "link", "../../../../secret.txt")) {
            assertTrue(rig.call(ctx, "linux_read_file", "path" to path).isError)
            assertTrue(hooks.asked.last(), secret.path in hooks.asked.last())
            assertTrue(rig.call(ctx, "linux_write_file", "path" to path, "content" to "changed").isError)
            assertTrue(hooks.asked.last(), secret.path in hooks.asked.last() && "changed" in hooks.asked.last())
            assertTrue(rig.call(ctx, "linux_edit_file", "path" to path, "old_text" to "secret", "new_text" to "x").isError)
        }
        assertEquals("secret", secret.readText())
        assertTrue(rig.call(ctx, "linux_list_files", "path" to folder.root.path).isError)
        assertEquals(10, hooks.asked.size)
        hooks.approve = true
        assertTrue(rig.call(ctx, "linux_read_file", "path" to "link").text.endsWith("secret"))
        assertFalse(rig.call(ctx, "linux_edit_file", "path" to "link", "old_text" to "secret", "new_text" to "open").isError)
        assertEquals("open", secret.readText())
        assertEquals(12, hooks.asked.size)
    }

    @Test fun aStrangersTaskAsksBeforeItWritesForOtherChats() = runBlocking {
        val stranger = LinuxRig.context(hooks, source = Source.RULE)
        assertFalse(rig.call(stranger, "linux_write_file", "path" to "own", "content" to "x").isError)
        assertEquals(0, hooks.asked.size)
        hooks.approve = false
        assertTrue(rig.call(stranger, "linux_write_file", "path" to "~/backstage/memory/note", "content" to "x").isError)
        assertEquals(1, hooks.asked.size)
    }

    @Test fun theSkillsCopyIsNotWritable() = runBlocking {
        val r = rig.call(ctx, "linux_write_file", "path" to "~/backstage/skills/x", "content" to "x")
        assertTrue(r.isError && "copy" in r.text)
    }

    @Test fun editsNeedAUniqueMatchAndReportCounts() = runBlocking {
        val file = File(rig.chat, "f")
        rig.call(ctx, "linux_write_file", "path" to "f", "content" to "a.b\na.b\nc\\1\$0\n")
        assertTrue("2 times" in rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "a.b", "new_text" to "x").text)
        assertTrue("does not occur" in rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "axb", "new_text" to "x").text)
        assertTrue("Replaced 2" in rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "a.b", "new_text" to "\$1\\", "replace_all" to true).text)
        assertTrue("Replaced 1" in rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "c\\1\$0\n", "new_text" to "").text)
        assertEquals("\$1\\\n\$1\\\n", file.readText())
    }

    @Test fun editsKeepWindowsLineEnds() = runBlocking {
        rig.call(ctx, "linux_write_file", "path" to "f", "content" to "a\r\nb\r\nc\r\n")
        assertFalse(rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "a\nb", "new_text" to "x\ny").isError)
        assertEquals("x\r\ny\r\nc\r\n", File(rig.chat, "f").readText())
    }

    @Test fun anEditOfAFileThatChangedSinceItWasReadIsRefused() = runBlocking {
        rig.call(ctx, "linux_write_file", "path" to "f", "content" to "one two")
        File(rig.chat, "f").writeText("one two three")
        val r = rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "one", "new_text" to "1")
        assertTrue(r.isError && "changed since" in r.text)
        rig.call(ctx, "linux_read_file", "path" to "f")
        assertFalse(rig.call(ctx, "linux_edit_file", "path" to "f", "old_text" to "one", "new_text" to "1").isError)
        assertEquals("1 two three", File(rig.chat, "f").readText())
    }

    @Test fun binaryMissingAndLongFilesAreReported() = runBlocking {
        rig.call(ctx, "linux_list_files")
        File(rig.chat, "bin").writeBytes(byteArrayOf(1, 0, 2))
        File(rig.chat, "latin").writeBytes(byteArrayOf(0xe4.toByte(), 65))
        File(rig.chat, "long").writeText((1..5_000).joinToString("\n") { "line $it " + "x".repeat(20) } + "\n" + "y".repeat(9_000))
        assertTrue("not UTF-8 text" in rig.call(ctx, "linux_read_file", "path" to "bin").text)
        assertTrue("not UTF-8 text" in rig.call(ctx, "linux_read_file", "path" to "latin").text)
        assertTrue("No such file" in rig.call(ctx, "linux_read_file", "path" to "nothing").text)
        assertTrue("Not a regular file" in rig.call(ctx, "linux_read_file", "path" to ".").text)
        val long = rig.call(ctx, "linux_read_file", "path" to "long").text
        assertTrue(long.length < 30_000 && "Go on with offset=" in long)
        assertTrue("7000 more characters" in rig.call(ctx, "linux_read_file", "path" to "long", "offset" to 5_001).text)
        assertTrue("only 5001 lines" in rig.call(ctx, "linux_read_file", "path" to "long", "offset" to 9_000).text)
        assertTrue("control characters" in rig.call(ctx, "linux_read_file", "path" to "a\nb").text)
    }

    @Test fun listsNamesOfAnyKind() = runBlocking {
        rig.call(ctx, "linux_list_files")
        listOf("b", "-a file", "ünï", "line\nbreak").forEach { File(rig.chat, it).writeText("x") }
        File(rig.chat, "sub/deep").mkdirs()
        Files.createSymbolicLink(File(rig.chat, "to").toPath(), File("b").toPath())
        val top = rig.call(ctx, "linux_list_files").text
        listOf(" b\n", " -a file\n", " ünï", " line?break\n", " sub/", " to -> b").forEach { assertTrue("$it in $top", it in top + "\n") }
        assertFalse("deep" in top)
        assertTrue("sub/deep/" in rig.call(ctx, "linux_list_files", "depth" to 2).text)
        assertTrue("(empty)" in rig.call(ctx, "linux_list_files", "path" to "sub/deep").text)
        assertTrue("Not a folder" in rig.call(ctx, "linux_list_files", "path" to "b").text)
    }

    @Test fun picturesAreRecognisedByTheirContent() = runBlocking {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0)
        rig.call(ctx, "linux_list_files")
        File(rig.chat, "p.txt").writeBytes(png)
        File(rig.chat, "fake.png").writeText("no picture")
        var seen: ByteArray? = null
        val tool = LinuxViewImageTool(LinuxAccess({ rig.host }, { rig.settings })) { seen = it; ScreenImage("QQ==", "image/png", 1, 1, 5, 6) }
        val r = tool.run(ctx, Args(JSONObject().put("path", "p.txt")))
        assertArrayEquals(png, seen)
        assertEquals("QQ==", r.image!!.base64)
        assertTrue("PNG, 5 x 6" in r.text)
        assertTrue("not a PNG" in tool.run(ctx, Args(JSONObject().put("path", "fake.png"))).text)
        assertTrue("use linux_view_image" in rig.call(ctx, "linux_read_file", "path" to "p.txt").text)
    }

    @Test fun picturesAreOfferedOnlyToModelsThatSee() {
        fun names(vision: Boolean) = rig.registry.forAgent(ToolRegistry.Availability(desktop = false, vision = vision)).map { it.name }
        assertTrue("linux_view_image" in names(true))
        assertFalse("linux_view_image" in names(false))
        assertTrue("linux_read_file" in names(false))
    }

    @Test fun nothingIsOfferedWithoutLinuxOrWhenSwitchedOff() {
        val before = LinuxHosts.current
        LinuxHosts.current = null
        try { assertFalse(LinuxTools.all().any { it.offered }) } finally { LinuxHosts.current = before }
        rig.settings = rig.settings.copy(enabled = false)
        assertFalse(rig.registry.tools.any { it.offered })
    }

    @Test fun aMissingContainerIsExplained() = runBlocking {
        val empty = object : LinuxHost by rig.local { override suspend fun containers() = emptyList<LinuxHost.Container>() }
        val r = ToolRegistry(LinuxTools.all(LinuxAccess({ empty }, { rig.settings }))).execute(ctx, "linux_status", JSONObject())
        assertTrue(r.isError && "No Linux is installed" in r.text)
    }

    @Test fun statusNamesTheWorkspaceAndFolders() = runBlocking {
        val r = rig.call(ctx, "linux_status").text
        listOf("Container: Debian", "User: ", "Free space: ", rig.chat.path, "Phone folders: none", "the user is asked each time", "scripts (phone help): no", "0 running").forEach { assertTrue("$it in $r", it in r) }
    }

    @Test fun backgroundJobsReportTheirOutputAndEnd() = runBlocking {
        val started = rig.call(ctx, "linux_shell", "command" to "echo first; while [ ! -e go ]; do sleep 0.1; done; echo second >&2; exit 4", "background" to true)
        val id = started.data!!.getString("job")
        assertTrue("in the background" in hooks.asked.single())
        suspend fun output() = rig.call(ctx, "linux_job", "action" to "output", "id" to id).text
        while ("first" !in output().substringAfter('\n')) delay(50)
        assertTrue("running" in rig.call(ctx, "linux_job", "action" to "status").text)
        File(rig.chat, "go").writeText("")
        while ("running" in rig.call(ctx, "linux_job", "action" to "status").text) delay(50)
        assertTrue(output(), "exit code 4" in output() && output().endsWith("first\nsecond"))
        assertTrue("no job" in rig.call(LinuxRig.context(hooks, thread = "chat-2"), "linux_job", "action" to "output", "id" to id).text)
        assertEquals(1, hooks.asked.size)
    }

    @Test fun jobsCanBeStoppedAndAreLimited() = runBlocking {
        val ids = (1..LinuxJobs.MAX_RUNNING).map { rig.call(ctx, "linux_shell", "command" to "echo begin; touch run$it; sleep 3; touch late$it", "background" to true).data!!.getString("job") }
        assertTrue("already" in rig.call(ctx, "linux_shell", "command" to "true", "background" to true).text)
        while (!File(rig.chat, "run1").exists()) delay(20)
        assertTrue("stopped" in rig.call(ctx, "linux_job", "action" to "stop", "id" to ids[0]).text)
        assertTrue(rig.call(ctx, "linux_job", "action" to "output", "id" to ids[0]).text.endsWith("\nbegin"))
        assertFalse(rig.call(ctx, "linux_shell", "command" to "true", "background" to true).isError)
        delay(3_300)
        assertFalse(File(rig.chat, "late1").exists())
    }

    @Test fun aJobThatCannotEnterItsFolderSaysWhy() = runBlocking {
        val id = rig.call(ctx, "linux_shell", "command" to "true", "directory" to "missing", "background" to true).data!!.getString("job")
        while ("running" in rig.call(ctx, "linux_job", "action" to "status").text) delay(50)
        assertTrue("missing" in rig.call(ctx, "linux_job", "action" to "output", "id" to id).text)
    }
}
