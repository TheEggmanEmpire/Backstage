package com.eggman.backstage.tools

import com.eggman.backstage.data.Settings
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.linux.AdbClient
import com.eggman.backstage.linux.AdbDiscovery
import com.eggman.backstage.linux.AdbError
import com.eggman.backstage.linux.FolderGuard
import com.eggman.backstage.linux.LinuxFileError
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.LinuxUnavailable
import org.json.JSONArray
import org.json.JSONObject

/** Other Android devices of the user (phones, tablets, TVs) over ADB in the network. This phone itself has adb_command. */
object AdbDeviceTools {
    fun all(): List<Tool> = AdbDeviceAccess().let { listOf(AdbDevicesTool(it), AdbDevicePairTool(it), AdbDeviceShellTool(it), AdbDeviceTransferTool(it), AdbDeviceScreenTool(it)) }
}

/** What these tools share: the way to a device and the user's approval. */
class AdbDeviceAccess(
    private val settings: () -> Settings = { Backstage.environment.settings },
    private val host: () -> LinuxHost? = { LinuxHosts.current },
    val find: suspend () -> List<AdbDiscovery.Device> = { AdbDiscovery.find(Backstage.context) },
    private val isThisPhone: suspend (String) -> Boolean = AdbDiscovery::isThisPhone,
) {
    val offered: Boolean get() = runCatching { host() != null && settings().linuxTools && settings().adbDevices }.getOrDefault(false)

    /** The "host:port" of [device]: an address, or a name from adb_devices. */
    suspend fun address(device: String, kinds: Set<AdbDiscovery.Kind> = setOf(AdbDiscovery.Kind.READY, AdbDiscovery.Kind.CLASSIC)): String {
        val text = device.trim()
        val match = ADDRESS.matchEntire(text) ?: throw ToolArgumentException("'device' must be an address like 192.168.1.20:37123 or a name from adb_devices")
        val port = match.groupValues[2]
        val address = when {
            port.isNotEmpty() -> text.also { if (port.toInt() !in 1..65_535) throw ToolArgumentException("The port must be between 1 and 65535") }
            else -> find().firstOrNull { it.kind in kinds && (it.name.equals(text, ignoreCase = true) || it.address.substringBeforeLast(':') == text) }?.address
                ?: if (IPV4.matches(text) && AdbDiscovery.Kind.CLASSIC in kinds) "$text:5555"
                else throw ToolFailure("“$text” does not announce itself in this network. Call adb_devices, or ask the user for the address with its port.")
        }
        if (isThisPhone(address.substringBeforeLast(':'))) throw ToolFailure("This address is this phone itself, which this tool does not reach. If you have adb_command, use that.")
        return address
    }

    /** The refusal to return, or null when [question] was approved. */
    suspend fun ask(ctx: ToolContext, question: String): ToolResult? = ctx.approveOrRefuse(LinuxAccess.visible(question)) { settings().adbDevicesAutoApprove }

    suspend fun folderProblem(shell: LinuxShell, path: String): String? = FolderGuard.problem(shell, path, FolderGuard.Change.WRITE, settings().folderRules)
    /**
     * Before "adb pull" copies [name] to [path]: keeps the file it replaces as the folder rules ask. adb copies into a
     * folder that exists, and merges a folder into one of the same name, which could replace any file in it. The reason
     * when nothing may be copied, or null.
     */
    suspend fun pullProblem(shell: LinuxShell, path: String, name: String): String? {
        val rules = settings().folderRules
        if (rules.values.none { it != com.eggman.backstage.data.FolderRule.FULL }) return null
        folderProblem(shell, path)?.let { return it }
        suspend fun folder(p: String) = shell.run("[ -d ${LinuxShell.quote(p)} ]", timeoutSeconds = 60).ok
        val target = if (folder(path)) "${path.trimEnd('/')}/$name" else path
        if (folder(target)) return FolderGuard.problem(shell, target, FolderGuard.Change.DELETE, rules)?.let { "$it Copy to a new folder name instead." }
        folderProblem(shell, target)?.let { return it }
        return FolderGuard.keep(shell, target, rules, settings().folderTrash).problem?.let { "Not done: $it" }
    }

    /** Runs [work]. When Linux has no adb, the user is asked to install it, and [work] runs once more. */
    suspend fun connect(ctx: ToolContext, work: suspend (AdbClient, LinuxShell) -> ToolResult): ToolResult {
        try {
            val shell = LinuxShell.open(host(), settings().linuxContainer)
            val client = AdbClient(shell)
            return try { work(client, shell) } catch (e: AdbError) {
                if (!e.adbMissing) throw e
                ctx.approveOrRefuse("Linux on this phone has no adb program. Install it from the package source of this Linux?") { false }?.let { return it }
                val done = client.install()
                if (!done.ok) return ToolResult.error("adb could not be installed:\n${done.output.takeLast(1_500)}")
                work(client, shell)
            }
        } catch (e: AdbError) { return ToolResult.error(e.message.orEmpty())
        } catch (e: LinuxUnavailable) { return ToolResult.error(e.message.orEmpty())
        } catch (e: LinuxFileError) { return ToolResult.error(e.message.orEmpty()) }
    }

    companion object {
        private val ADDRESS = Regex("([A-Za-z0-9][A-Za-z0-9._-]{0,252})(?::([0-9]{1,5}))?")
        private val IPV4 = Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")
        private const val MAX_PATH = 1_000

        /** The absolute path in argument [name]; it is shown in full in the question. */
        fun path(args: Args, name: String): String = args.string(name).also {
            if (!it.startsWith("/")) throw ToolArgumentException("'$name' must be an absolute path")
            if (it.length > MAX_PATH || it.any(Char::isISOControl)) throw ToolArgumentException("'$name' must have at most $MAX_PATH characters and no control characters")
        }
        val DEVICE = "device" to Schema.str("The device's address with port (192.168.1.20:37123) or its name from adb_devices")

        fun result(r: LinuxShell.Result, timeout: Int): ToolResult =
            ToolResult("${if (r.timedOut) "Stopped after $timeout s." else "Exit code ${r.exitCode}"}${if (r.truncated) " (output cut in the middle)" else ""}\n${r.output}".trimEnd(),
                isError = r.exitCode != 0, data = JSONObject().put("exit_code", r.exitCode).put("timed_out", r.timedOut).put("truncated", r.truncated))
    }
}

/** Common traits: none of these tools works on this phone's screens, and each asks for approval itself. */
abstract class AdbDeviceTool(protected val access: AdbDeviceAccess) : Tool {
    override val targets = emptySet<com.eggman.backstage.exec.TargetKind>()
    override val offered get() = access.offered
    override val guarded = true
}

class AdbDevicesTool(access: AdbDeviceAccess) : AdbDeviceTool(access) {
    override val name = "adb_devices"
    override val description = "Find other Android devices (phones, tablets, TVs) in this network that have ADB debugging on. state ready: usable when paired; pairing: shows a pairing code right now; classic: debugging on a fixed port. " +
        "A device that is missing can still be reached by its address."
    override val schema = Schema.obj()

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val found = access.find()
        val list = JSONArray()
        found.forEach { list.put(JSONObject().put("name", it.name).put("address", it.address).put("state", it.kind.name.lowercase())) }
        val note = if (found.isNotEmpty()) "" else "\nNothing found. On the other device: Developer options → Wireless debugging on, same Wi-Fi as this phone. Some networks hide devices from each other; then ask the user for the address shown there."
        return ToolResult(JSONObject().put("devices", list).toString() + note)
    }
}

class AdbDevicePairTool(access: AdbDeviceAccess) : AdbDeviceTool(access) {
    override val name = "adb_device_pair"
    override val description = "Pair with another Android device once, so that the other adb_device tools can use it. The user opens Developer options → Wireless debugging → Pair device with pairing code there and keeps the dialog open. " +
        "Its address is found by itself when it announces itself; the user is asked for the code if it is not given. The user approves the pairing."
    override val schema = Schema.obj(
        "device" to Schema.str("The IP address and port shown in the pairing dialog (not the port of the Wireless debugging page). Leave out to use the only device that shows a pairing code"),
        "code" to Schema.str("The six-digit pairing code, if the user gave it"),
    )
    override val mutating = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val pairing = setOf(AdbDiscovery.Kind.PAIRING)
        val address = args.optString("device")?.takeIf { it.isNotBlank() }?.let { access.address(it, pairing) } ?: run {
            val shown = access.find().filter { it.kind == AdbDiscovery.Kind.PAIRING }
            shown.singleOrNull()?.address ?: return ToolResult.error(if (shown.isEmpty()) "No device shows a pairing code. The user opens Developer options → Wireless debugging → Pair device with pairing code on it. If it still is not found, pass the address shown there."
                else "Several devices show a pairing code: ${shown.joinToString { "${it.name} (${it.address})" }}. Pass 'device'.")
        }
        // Trust between two devices outlasts the task: the Auto switch does not cover it.
        ctx.approveOrRefuse("Pair this phone's Linux with the Android device at $address? Afterwards the agent can control that device over ADB until the pairing is removed there.") { false }?.let { return it }
        val code = (args.optString("code")?.takeIf { it.isNotBlank() } ?: ctx.hooks?.ask("Which pairing code does the device at $address show?", emptyList())).orEmpty().filterNot { it.isWhitespace() }
        if (!code.matches(Regex("[0-9]{6}"))) return ToolResult.error("The pairing code has six digits. Ask the user for the code the other device shows now.")
        return access.connect(ctx) { client, _ ->
            client.pair(address, code)
            ToolResult("Paired. adb_devices shows the address for commands: it has another port than the pairing.")
        }
    }
}

class AdbDeviceShellTool(access: AdbDeviceAccess) : AdbDeviceTool(access) {
    override val name = "adb_device_shell"
    override val description = "Run a shell command on ANOTHER Android device over ADB, as its shell user: pm, am, settings, dumpsys, input, getprop, logcat -d. It does not work for this phone itself. The user approves each command unless Auto is on."
    override val schema = Schema.obj(
        AdbDeviceAccess.DEVICE,
        "command" to Schema.str("The device shell command, without \"adb shell\" (at most $MAX_COMMAND characters)").put("maxLength", MAX_COMMAND),
        "timeout_seconds" to Schema.int("5 to 1800, default 60").put("default", 60),
        required = listOf("device", "command"),
    )
    override val mutating = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val command = args.string("command").replace("\r\n", "\n").trim()
        if (command.isEmpty()) throw ToolArgumentException("'command' must not be empty")
        if (command.length > MAX_COMMAND) throw ToolArgumentException("'command' must be at most $MAX_COMMAND characters, so that the approval can show it in full")
        if ('\u0000' in command) throw ToolArgumentException("'command' must not contain NUL")
        if (command.startsWith("-")) throw ToolArgumentException("'command' must start with a command, not with an option")
        val timeout = (args.optInt("timeout_seconds") ?: 60).coerceIn(5, 1_800)
        val address = access.address(args.string("device"))
        access.ask(ctx, "Run this command on the Android device at $address?\n\n$command")?.let { return it }
        return access.connect(ctx) { client, _ -> AdbDeviceAccess.result(client.run(address, "timeout $timeout adb shell ${LinuxShell.quote(command)}", timeout), timeout) }
    }

    private companion object { const val MAX_COMMAND = 4_000 }
}

class AdbDeviceTransferTool(access: AdbDeviceAccess) : AdbDeviceTool(access) {
    override val name = "adb_device_transfer"
    override val description = "Install an app on another Android device, or copy files and folders to or from it over ADB. The other side is always a path in this phone's Linux; file_to_linux and file_from_linux connect it with the chat's files. The user approves each transfer unless Auto is on."
    override val schema = Schema.obj(
        AdbDeviceAccess.DEVICE,
        "action" to Schema.str("install: install or update the APK linux_path; push: copy linux_path to device_path; pull: copy device_path to linux_path").put("enum", JSONArray(ACTIONS)),
        "linux_path" to Schema.str("Absolute path in this phone's Linux"),
        "device_path" to Schema.str("push and pull: absolute path on the other device, for example /sdcard/Download/a.txt"),
        required = listOf("device", "action", "linux_path"),
    )
    override val mutating = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val action = args.string("action")
        if (action !in ACTIONS) throw ToolArgumentException("'action' must be one of ${ACTIONS.joinToString()}")
        val linux = AdbDeviceAccess.path(args, "linux_path")
        val remote = if (action == "install") "" else AdbDeviceAccess.path(args, "device_path")
        val address = access.address(args.string("device"))
        access.ask(ctx, when (action) {
            "install" -> "Install this app on the Android device at $address?\n\n$linux"
            "push" -> "Copy from this phone's Linux\n\n$linux\n\nto the Android device at $address?\n\n$remote"
            else -> "Copy from the Android device at $address\n\n$remote\n\nto this phone's Linux?\n\n$linux"
        })?.let { return it }
        val from = LinuxShell.quote(linux)
        val to = LinuxShell.quote(remote)
        return access.connect(ctx) { client, shell ->
            if (action == "pull") access.pullProblem(shell, linux, remote.trimEnd('/').substringAfterLast('/'))?.let { return@connect ToolResult.error(it) }
            AdbDeviceAccess.result(client.run(address, when (action) {
                "install" -> "timeout $SECONDS adb install -r $from"
                "push" -> "timeout $SECONDS adb push $from $to"
                else -> "timeout $SECONDS adb pull $to $from"
            }, SECONDS, maxOutput = 4_000), SECONDS)
        }
    }

    private companion object {
        val ACTIONS = listOf("install", "push", "pull")
        const val SECONDS = 1_200
    }
}

class AdbDeviceScreenTool(access: AdbDeviceAccess) : AdbDeviceTool(access) {
    override val name = "adb_device_screen"
    override val description = "Take a screenshot of another Android device over ADB and look at it. To operate that device use adb_device_shell with input tap X Y, input swipe, input text or input keyevent; coordinates are pixels of its full resolution, which the result names. The user approves each look unless Auto is on."
    override val schema = Schema.obj(AdbDeviceAccess.DEVICE, required = listOf("device"))
    override val mutating = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        if (!ctx.visionEnabled) return ToolResult.error("The current model cannot see pictures. Use adb_device_shell with \"uiautomator dump /dev/tty\" to read the screen as text.")
        val address = access.address(args.string("device"))
        access.ask(ctx, "Take a screenshot of the Android device at $address?")?.let { return it }
        return access.connect(ctx) { client, shell ->
            val file = "${LinuxShell.RUN}/${LinuxShell.newId()}.png"
            try {
                val r = client.run(address, "umask 077; timeout 60 adb exec-out screencap -p > $file", 60)
                if (!r.ok) return@connect ToolResult.error("The screenshot failed: ${r.output.takeLast(500)}")
                val image = LinuxImages.encode(shell.read(file).bytes) ?: return@connect ToolResult.error("The device sent no picture. Its screen may be off or protected.")
                ToolResult("Screenshot of $address, full resolution ${image.displayWidth}x${image.displayHeight}; the picture is ${image.width}x${image.height}.", image = image)
            } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { shell.run("rm -f $file", timeoutSeconds = 20) } } }
        }
    }
}
