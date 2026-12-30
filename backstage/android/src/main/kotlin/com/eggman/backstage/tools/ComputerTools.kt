package com.eggman.backstage.tools

import com.eggman.backstage.data.Computer
import com.eggman.backstage.data.Settings
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.linux.ComputerError
import com.eggman.backstage.linux.FolderGuard
import com.eggman.backstage.linux.LinuxFileError
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.LinuxUnavailable
import com.eggman.backstage.linux.SshClient
import com.eggman.backstage.linux.SshRemote
import com.eggman.backstage.linux.SshTarget
import org.json.JSONArray
import org.json.JSONObject

/** Commands and files on the user's own computers over SSH. */
object ComputerTools {
    fun all(): List<Tool> = ComputerAccess().let { listOf(ComputersListTool(it), ComputerShellTool(it), ComputerReadFileTool(it), ComputerWriteFileTool(it)) }
}

/** What the computer tools share: the configured computers, the way to them and the user's approval. */
class ComputerAccess(
    private val settings: () -> Settings = { Backstage.environment.settings },
    private val host: () -> LinuxHost? = { LinuxHosts.current },
) {
    fun computers(): List<Computer> = settings().computers.filter { it.enabled }

    val offered: Boolean get() = runCatching { host() != null && settings().linuxTools && computers().isNotEmpty() }.getOrDefault(false)

    fun computer(name: String): Computer {
        val all = computers()
        val found = all.filter { it.id == name }.ifEmpty { all.filter { it.name.equals(name.trim(), ignoreCase = true) } }
            .ifEmpty { all.filter { SshTarget.host(it.host) == SshTarget.host(name) } }
        return found.singleOrNull() ?: throw ToolArgumentException(
            if (found.size > 1) "Several computers are called '$name'. Use the id from computers_list." else "There is no computer '$name'. Known: ${all.joinToString { it.name }.ifEmpty { "none" }}")
    }

    fun label(c: Computer): String = "“${c.name}” (${SshTarget.address(c)})"

    /** The refusal to return, or null when [question] was approved. */
    suspend fun ask(ctx: ToolContext, question: String): ToolResult? = ctx.approveOrRefuse(question) { settings().computersAutoApprove }

    suspend fun shell(): LinuxShell = LinuxShell.open(host(), settings().linuxContainer)

    /** Why the agent may not write [path] in Linux, or null. */
    suspend fun folderProblem(shell: LinuxShell, path: String): String? = FolderGuard.problem(shell, path, FolderGuard.Change.WRITE, settings().folderRules)
    /** Before the file [path] is replaced: keeps its content as the folder rules ask. The reason when it must stay, or null. */
    suspend fun keep(shell: LinuxShell, path: String): String? = settings().run { FolderGuard.keep(shell, path, folderRules, folderTrash) }.problem

    /** Runs [work] with the SSH client. When Linux has none, the user is asked to install it, and [work] runs once more. */
    suspend fun connect(ctx: ToolContext, work: suspend (SshClient, LinuxShell) -> ToolResult): ToolResult {
        try {
            val shell = shell()
            val client = SshClient(host() ?: throw LinuxUnavailable("Linux is not part of this build."), shell.containerId)
            return try { work(client, shell) } catch (e: ComputerError) {
                if (!e.sshMissing) throw e
                // The Auto switch is about commands on computers, not about new software on the phone.
                ctx.approveOrRefuse("Linux on this phone has no SSH client. Install the OpenSSH client from the package source of this Linux?") { false }?.let { return it }
                val done = client.install()
                if (!done.ok) return ToolResult.error("The SSH client could not be installed:\n${done.output.takeLast(1_500)}")
                work(client, shell)
            }
        } catch (e: ComputerError) { return ToolResult.error(e.message.orEmpty())
        } catch (e: LinuxUnavailable) { return ToolResult.error(e.message.orEmpty())
        } catch (e: LinuxFileError) { return ToolResult.error(e.message.orEmpty())
        } catch (e: java.io.IOException) { return ToolResult.error("The connection could not be made: ${e.message}") }
    }

    companion object {
        /** Line breaks and tabs are shown as they are; other control characters could hide a part of an approval question. */
        fun shown(name: String, value: String, max: Int, lines: Boolean): String {
            if (value.isBlank()) throw ToolArgumentException("'$name' must not be empty")
            if (value.length > max) throw ToolArgumentException("'$name' must be at most $max characters, so that the approval can show it in full")
            if (value.any { hidden(it) || !lines && (it == '\n' || it == '\t') }) throw ToolArgumentException("'$name' must not contain control characters")
            return value
        }

        fun path(args: Args, name: String): String = shown(name, args.string(name), SshRemote.MAX_PATH, lines = false)
        fun linuxPath(args: Args): String? = args.optString("linux_path")?.let {
            shown("linux_path", it, SshRemote.MAX_PATH, lines = false).also { p -> if (!p.startsWith("/")) throw ToolArgumentException("'linux_path' must be an absolute path in Linux") }
        }

        private fun hidden(c: Char) = c.isISOControl() && c != '\n' && c != '\t' || c in BIDI
        /** [text] for an approval question: characters that could disguise it are shown as a replacement mark. */
        fun visible(text: String): String = text.replace("\r\n", "\n").map { if (hidden(it)) '\uFFFD' else it }.joinToString("")

        private val BIDI = ('\u202A'..'\u202E') + ('\u2066'..'\u2069')
        val COMPUTER = "computer" to Schema.str("The computer's name or id from computers_list")
    }
}

class ComputersListTool(private val access: ComputerAccess) : Tool {
    override val name = "computers_list"
    override val description = "List the user's own computers that computer_shell, computer_read_file and computer_write_file can reach over SSH."
    override val schema = Schema.obj()
    override val targets = emptySet<com.eggman.backstage.exec.TargetKind>()
    override val offered get() = access.offered
    override val guarded = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val list = JSONArray()
        access.computers().forEach { c ->
            list.put(JSONObject().put("id", c.id).put("name", c.name).put("host", SshTarget.host(c.host)).put("system", if (c.windows) "windows" else "posix")
                .apply { if (c.knownHosts.isBlank()) put("note", "Not confirmed yet: the user has to press Connect in Backstage's settings under Computers & devices.") })
        }
        return ToolResult(JSONObject().put("computers", list).toString())
    }
}

class ComputerShellTool(private val access: ComputerAccess) : Tool {
    override val name = "computer_shell"
    override val description = "Run a command on one of the user's own computers over SSH, with the user's rights there. Mac and Linux: the login shell; Windows: PowerShell. " +
        "Every call is a new session in the home folder: use cd in the same command. Programs that wait for input do not work. The user approves each command unless Auto is on."
    override val schema = Schema.obj(
        ComputerAccess.COMPUTER,
        "command" to Schema.str("The complete command or short script (at most $MAX_COMMAND characters)").put("maxLength", MAX_COMMAND),
        "timeout_seconds" to Schema.int("5 to 3600, default 120").put("default", 120),
        required = listOf("computer", "command"),
    )
    override val targets = emptySet<com.eggman.backstage.exec.TargetKind>()
    override val mutating = true
    override val offered get() = access.offered
    override val guarded = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val computer = access.computer(args.string("computer"))
        val command = ComputerAccess.shown("command", args.string("command").replace("\r\n", "\n"), MAX_COMMAND, lines = true)
        // Too long for Windows: nobody is asked to approve what cannot run.
        if (computer.windows) try { SshRemote.powershell(SshRemote.windowsCommand(command)) } catch (e: ComputerError) { throw ToolArgumentException(e.message.orEmpty()) }
        val timeout = (args.optInt("timeout_seconds") ?: 120).coerceIn(5, LinuxShell.MAX_SECONDS)
        access.ask(ctx, "Run this command on ${access.label(computer)}?\n\n$command")?.let { return it }
        return access.connect(ctx) { client, _ ->
            val r = client.run(computer, command, timeout)
            val end = if (r.timedOut) "Stopped after $timeout s. What it started may still run on the computer." else "Exit code ${r.exitCode}"
            ToolResult("$end${if (r.truncated) " (output cut in the middle)" else ""}\n${r.output}".trimEnd(), isError = r.exitCode != 0,
                data = JSONObject().put("exit_code", r.exitCode).put("timed_out", r.timedOut).put("truncated", r.truncated))
        }
    }

    private companion object { const val MAX_COMMAND = 4_000 }
}

class ComputerReadFileTool(private val access: ComputerAccess) : Tool {
    override val name = "computer_read_file"
    override val description = "Read a file on one of the user's own computers: a text comes back as the result, or any file up to 10 MB is copied to linux_path in this phone's Linux. The user approves each read unless Auto is on."
    override val schema = Schema.obj(
        ComputerAccess.COMPUTER,
        "path" to Schema.str("The file on the computer: an absolute path, or one below the home folder"),
        "offset" to Schema.int("Start at this byte (default 0), to read on in a long text"),
        "linux_path" to Schema.str("Copy the whole file to this absolute path in Linux instead of returning its text; replaces a file there"),
        required = listOf("computer", "path"),
    )
    override val targets = emptySet<com.eggman.backstage.exec.TargetKind>()
    override val mutating = true
    override val offered get() = access.offered
    override val guarded = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val computer = access.computer(args.string("computer"))
        val path = ComputerAccess.path(args, "path")
        val copy = ComputerAccess.linuxPath(args)
        val offset = (args.optInt("offset") ?: 0).toLong()
        if (offset < 0) throw ToolArgumentException("'offset' must not be negative")
        if (copy != null && offset != 0L) throw ToolArgumentException("'offset' works only without 'linux_path'")
        access.ask(ctx, "Read this file on ${access.label(computer)}?\n\n$path" + if (copy == null) "" else "\n\nand save it in this phone's Linux as\n\n$copy")?.let { return it }
        return access.connect(ctx) { client, shell ->
            if (copy != null) {
                access.folderProblem(shell, copy)?.let { return@connect ToolResult.error(it) }
                val file = client.read(computer, path)
                if (file.size > file.bytes.size) return@connect ToolResult.error("The file has ${file.size} bytes. At most ${LinuxShell.MAX_FILE / 1_048_576} MB can be copied.")
                access.keep(shell, copy)?.let { return@connect ToolResult.error("Not done: $it") }
                shell.write(copy, file.bytes)
                return@connect ToolResult("Copied ${file.bytes.size} bytes to $copy.")
            }
            val file = client.read(computer, path, offset, MAX_TEXT)
            if (file.bytes.any { it == 0.toByte() }) return@connect ToolResult.error("This is not a text file (${file.size} bytes). Pass linux_path to copy it to Linux.")
            // A character that the limit cut in two belongs to the next part.
            var size = file.bytes.size
            if (offset + size < file.size) {
                val last = (size - 1 downTo maxOf(0, size - 4)).firstOrNull { file.bytes[it].toInt() and 0xC0 != 0x80 }
                if (last != null && file.bytes[last] < 0 && last > 0) size = last
            }
            val next = offset + size
            ToolResult(String(file.bytes, 0, size) + if (next < file.size) "\n[... ${file.size - next} of ${file.size} bytes follow: read on with offset $next ...]" else "")
        }
    }

    private companion object { const val MAX_TEXT = 30_000 }
}

class ComputerWriteFileTool(private val access: ComputerAccess) : Tool {
    override val name = "computer_write_file"
    override val description = "Create or replace a file on one of the user's own computers, with a text or with a copy of a file (up to 10 MB) from this phone's Linux. Missing folders are created. The user approves each write unless Auto is on."
    override val schema = Schema.obj(
        ComputerAccess.COMPUTER,
        "path" to Schema.str("The file on the computer: an absolute path, or one below the home folder"),
        "content" to Schema.str("The complete new text of the file"),
        "linux_path" to Schema.str("Instead of content: the absolute path of a file in Linux to copy"),
        required = listOf("computer", "path"),
    )
    override val targets = emptySet<com.eggman.backstage.exec.TargetKind>()
    override val mutating = true
    override val offered get() = access.offered
    override val guarded = true

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val computer = access.computer(args.string("computer"))
        val path = ComputerAccess.path(args, "path")
        val source = ComputerAccess.linuxPath(args)
        val content = if (args.has("content")) args.json.get("content").toString() else null
        if ((content == null) == (source == null)) throw ToolArgumentException("Pass either 'content' or 'linux_path'")
        val bytes = content?.toByteArray()
        if (bytes != null && bytes.size > LinuxShell.MAX_FILE) throw ToolArgumentException("'content' is larger than ${LinuxShell.MAX_FILE / 1_048_576} MB")
        val what = when {
            bytes == null -> "with a copy of this file from this phone's Linux?\n\n$source"
            content.length <= MAX_SHOWN -> "with this text (${bytes.size} bytes)?\n\n${ComputerAccess.visible(content)}"
            else -> "with a text of ${bytes.size} bytes? Only its first $MAX_SHOWN characters are shown here:\n\n${ComputerAccess.visible(content.take(MAX_SHOWN))}\n[... ${content.length - MAX_SHOWN} more characters ...]"
        }
        access.ask(ctx, "Create or replace this file on ${access.label(computer)}\n\n$path\n\n$what")?.let { return it }
        return access.connect(ctx) { client, shell ->
            val data = bytes ?: shell.read(source!!).let { file ->
                if (file.size > file.bytes.size) return@connect ToolResult.error("The file has ${file.size} bytes. At most ${LinuxShell.MAX_FILE / 1_048_576} MB can be copied.")
                file.bytes
            }
            client.write(computer, path, data)
            ToolResult("Wrote ${data.size} bytes to $path on ${computer.name}.")
        }
    }

    private companion object { const val MAX_SHOWN = 3_000 }
}
