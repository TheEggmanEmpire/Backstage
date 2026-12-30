package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.linux.AdbDiscovery
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.testutil.LocalLinuxHost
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

/** Runs the real container scripts with a stand-in for the adb program that notes how it was called. */
class AdbDeviceToolsTest {
    @get:Rule val folder = TemporaryFolder()
    private val settings = Settings(MemoryStore())
    private val host by lazy { LocalLinuxHost(folder.root) }
    /** [host] with the stand-in first in its PATH. */
    private val linux by lazy {
        object : LinuxHost by host {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) =
                host.run(containerId, "export PATH=\"${folder.root}/bin:\$PATH\"\n$script", timeoutSeconds)
        }
    }
    private var around = listOf(
        AdbDiscovery.Device("adb-TAB-1", AdbDiscovery.Kind.READY, "192.168.1.20:37123"),
        AdbDiscovery.Device("adb-TAB-1", AdbDiscovery.Kind.PAIRING, "192.168.1.20:40001"),
    )
    private val access = AdbDeviceAccess({ settings }, { linux }, { around }, { it == "192.168.1.5" || it == "localhost" })
    private val calls get() = File(folder.root, "calls").takeIf { it.exists() }?.readText().orEmpty()
    private val hooks = RecordingHooks()

    @Before fun start() {
        assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())
        adb("connected to x")
    }

    private fun adb(connect: String) {
        val bin = File(folder.root, "bin").apply { mkdirs() }
        File(bin, "adb").apply {
            writeText($$"""
                #!/bin/bash
                [ "$1" = server ] || echo "${ANDROID_SERIAL:-none} $*" >> "$${folder.root}/calls"
                case "$1" in
                  server) echo "$ADB_SERVER_SOCKET" > "$${folder.root}/socket"; printf 'OK\n' >&3; exec sleep 60 ;;
                  connect) echo "$$connect" ;;
                  pair) read -r code; echo "Enter pairing code: "; [ "$code" = 123456 ] && echo "Successfully paired to $2" || { echo "Failed: Wrong password"; exit 1; } ;;
                  pull) cp -r "$2" "$3" ;;
                  shell) shift; bash -c "$*" ;;
                esac
            """.trimIndent())
            setExecutable(true)
        }
    }

    private fun run(tool: Tool, hooks: AgentHooks? = this.hooks, vararg a: Pair<String, Any>, request: TaskRequest? = null) = runBlocking {
        val base = TestToolContext(hooks = hooks)
        tool.run(object : ToolContext by base { override val taskRequest = request }, Args(JSONObject(mapOf(*a))))
    }

    @Test fun whatAPulledFileReplacesInAProtectedFolderStays() {
        val remote = File(folder.root, "remote").apply { mkdirs() }
        File(remote, "a.txt").writeText("new")
        File(remote, "Album").mkdirs(); File(remote, "Album/p.jpg").writeText("new")
        val keep = File(folder.root, "Keep it's").apply { mkdirs() }
        File(keep, "a.txt").writeText("old"); File(keep, "Album").mkdirs(); File(keep, "Album/p.jpg").writeText("old")
        settings.folderRules = mapOf(keep.canonicalPath to FolderRule.KEEP)
        fun pull(from: String, to: String) = run(AdbDeviceTransferTool(access),
            a = arrayOf("device" to "adb-tab-1", "action" to "pull", "device_path" to "$remote/$from", "linux_path" to to))
        settings.folderTrash = false
        for (to in listOf(keep.path, "$keep/a.txt")) assertTrue(to, pull("a.txt", to).isError)
        settings.folderTrash = true
        assertTrue(pull("Album", keep.path).let { it.isError && "new folder name" in it.text })
        assertEquals("oldold", File(keep, "a.txt").readText() + File(keep, "Album/p.jpg").readText())
        pull("a.txt", keep.path).let { assertFalse(it.text, it.isError) }
        assertEquals("new", File(keep, "a.txt").readText())
        assertTrue(File(folder.root, ".backstage-trash").walkTopDown().any { it.isFile && it.name == "a.txt" && it.readText() == "old" })
        pull("Album", "$keep/New").let { assertFalse(it.text, it.isError) }
        assertEquals("new", File(keep, "New/p.jpg").readText())
    }

    @Test fun aCommandRunsOnTheNamedDeviceAfterApproval() {
        val r = run(AdbDeviceShellTool(access), a = arrayOf("device" to "adb-tab-1", "command" to "echo 'a  b'; exit 3"))
        assertEquals("confirm:Run this command on the Android device at 192.168.1.20:37123?\n\necho 'a  b'; exit 3", hooks.asked.single())
        assertTrue(r.text, r.isError && r.text == "Exit code 3\na  b")
        assertTrue(calls, calls.lines().any { it.startsWith("192.168.1.20:37123 shell") })
        assertTrue(File(folder.root, "socket").readText().startsWith("localabstract:backstage-"))
    }

    @Test fun nothingRunsWithoutApproval() {
        for (h in listOf(RecordingHooks(approve = false), null)) {
            assertTrue(run(AdbDeviceShellTool(access), h, "device" to "10.0.0.2:5555", "command" to "id").isError)
            assertTrue(run(AdbDeviceTransferTool(access), h, "device" to "10.0.0.2", "action" to "install", "linux_path" to "/a.apk").isError)
            assertTrue(run(AdbDevicePairTool(access), h, "code" to "123456").isError)
        }
        assertTrue(host.scripts.isEmpty())
    }

    @Test fun autoNeverCoversPairingOrTasksOfSomeoneElse() {
        settings.adbDevicesAutoApprove = true
        assertFalse(run(AdbDeviceShellTool(access), null, "device" to "10.0.0.2:5555", "command" to "true").isError)
        assertTrue(run(AdbDevicePairTool(access), null, "code" to "123456").isError)
        run(AdbDeviceShellTool(access), hooks, "device" to "10.0.0.2:5555", "command" to "true", request = TaskRequest("x", Source.RULE))
        assertEquals(1, hooks.asked.size)
        for (tool in AdbDeviceTools.all()) assertTrue(tool.name, tool.guarded)
    }

    @Test fun thisPhoneIsLeftToItsOwnTool() {
        for (own in listOf("192.168.1.5:5555", "localhost:5555"))
            assertTrue(assertThrows(ToolFailure::class.java) { run(AdbDeviceShellTool(access), a = arrayOf("device" to own, "command" to "id")) }.message!!.contains("adb_command"))
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun pairingUsesTheOnlyDeviceThatShowsACodeAndHidesTheCodeFromTheArguments() {
        val r = run(AdbDevicePairTool(access), a = arrayOf("code" to "123 456"))
        assertFalse(r.text, r.isError)
        assertTrue(calls, calls.contains("pair 192.168.1.20:40001\n") && "123456" !in calls)
        assertTrue(host.scripts.none { "123456" in it })
        assertTrue(run(AdbDevicePairTool(access), a = arrayOf("code" to "654321")).text.contains("Pairing failed"))
        assertTrue(run(AdbDevicePairTool(access), a = arrayOf("code" to "12")).isError)
        around = emptyList()
        assertTrue(run(AdbDevicePairTool(access), a = arrayOf("code" to "123456")).text.contains("No device shows a pairing code"))
    }

    @Test fun aRefusedOrUntrustedConnectionIsExplained() {
        adb("failed to connect to '10.0.0.2:5555': Connection refused")
        assertTrue(run(AdbDeviceShellTool(access), a = arrayOf("device" to "10.0.0.2", "command" to "id")).text.contains("cannot be reached"))
        assertFalse(calls.contains("shell"))
    }

    @Test fun aMissingProgramIsInstalledOnlyWhenTheUserAgrees() {
        File(folder.root, "bin/adb").delete()
        assumeTrue(ProcessBuilder("sh", "-c", "command -v adb").start().waitFor() != 0)
        val h = RecordingHooks(approve = false)
        settings.adbDevicesAutoApprove = true
        assertTrue(run(AdbDeviceShellTool(access), h, "device" to "10.0.0.2:5555", "command" to "id").isError)
        assertTrue(h.asked.single().contains("no adb program"))
    }

    @Test fun hostileArgumentsAreRefusedBeforeTheQuestion() {
        for (device in listOf("a b", "-s", "x;id", "10.0.0.2:99999", "")) assertThrows(device, ToolArgumentException::class.java) { run(AdbDeviceShellTool(access), a = arrayOf("device" to device, "command" to "id")) }
        for (command in listOf(" ", "-T id", "a\u0000b", "x".repeat(4_001))) assertThrows(ToolArgumentException::class.java) { run(AdbDeviceShellTool(access), a = arrayOf("device" to "10.0.0.2:5555", "command" to command)) }
        assertThrows(ToolArgumentException::class.java) { run(AdbDeviceTransferTool(access), a = arrayOf("device" to "10.0.0.2:5555", "action" to "push", "linux_path" to "/a", "device_path" to "rel")) }
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun invisibleCharactersAreWrittenOutInTheQuestion() {
        run(AdbDeviceShellTool(access), a = arrayOf("device" to "10.0.0.2:5555", "command" to "echo \u202Egnp"))
        assertTrue(hooks.asked.single(), "‹U+202E›" in hooks.asked.single())
    }
}
