package com.eggman.backstage.tools

import com.eggman.backstage.agent.PeekableContext
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.linux.FolderGuard
import com.eggman.backstage.linux.LinuxFileError
import com.eggman.backstage.linux.LinuxJobs
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.PhoneCommandServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONObject

/** Runs a command in the phone's Linux, after the user's approval or with their Auto setting. */
class LinuxShellTool(private val linux: LinuxAccess, private val jobs: LinuxJobs = LinuxJobs.shared) : Tool {
    override val name = "linux_shell"
    override val description = "Run a bash command in the phone's Linux container (a small distribution with its own package manager, separate from Android). " +
        "It starts in this chat's workspace folder and returns the exit code and the output, long output cut in the middle. Nothing can be typed in while it runs, so use options like -y. " +
        "For work that takes minutes set background=true: it returns a job id for linux_job. Write long scripts to a file first, then run the file."
    override val schema = Schema.obj(
        "command" to Schema.str("The bash command, at most $MAX_COMMAND characters").put("maxLength", MAX_COMMAND),
        "directory" to Schema.str("Folder to run it in (default: the chat's workspace; relative paths start there)"),
        "timeout_seconds" to Schema.int("The command is ended after this time (default 900, at most ${LinuxShell.MAX_SECONDS}; background jobs default to ${LinuxShell.MAX_SECONDS})"),
        "background" to Schema.bool("Run it as a background job and return at once"),
        required = listOf("command"),
    )
    override val targets = emptySet<TargetKind>()
    override val mutating = true
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        val command = args.string("command")
        if (command.isBlank()) throw ToolArgumentException("command must not be empty")
        if ('\u0000' in command) throw ToolArgumentException("command must not contain NUL")
        if (command.length > MAX_COMMAND) {
            throw ToolArgumentException("command is longer than $MAX_COMMAND characters, too long to show in a question. Write it to a file with linux_write_file and run that")
        }
        val background = args.bool("background", false)
        val seconds = (args.optInt("timeout_seconds") ?: if (background) LinuxShell.MAX_SECONDS else 900).coerceIn(1, LinuxShell.MAX_SECONDS)
        val session = linux.open(ctx)
        if (session.host.privileged) AdbCommand.refuseAccessibilitySettingsWrite(command)
        val directory = args.optString("directory")?.let { session.workspace.place(session.shell, it).path } ?: session.workspace.path
        val question = "Run in Linux${session.identity()}${if (background) ", in the background" else ""}?\n\n$command" +
            if (directory == session.workspace.path) "" else "\n\nFolder: $directory"
        session.approve(ctx, question)?.let { return@linuxResult it }

        val environment = FolderGuard.environment(session.shell, session.settings.folderRules, session.settings.folderTrash) +
            ("BACKSTAGE_WORKSPACE" to session.workspace.path)
        val phone = ctx.phoneTools?.takeIf { session.settings.phoneCommands && (!background || it.shareWithJobs()) }
        suspend fun execute(id: String?, server: PhoneCommandServer?): LinuxShell.Result = try {
            val setup = if (server == null) "" else PhoneCommandServer.SETUP
            session.shell.run(setup + command, directory, environment + server?.environment.orEmpty(), seconds, MAX_OUTPUT, id)
        } finally {
            server?.close()
        }

        if (background) {
            val server = phone?.let { PhoneCommandServer(ctx, it, it.scope) }
            val job = try { jobs.start(session.chat, command, session.shell) { execute(it, server) } } catch (e: ToolFailure) { server?.close(); throw e }
            return@linuxResult ToolResult("Started ${job.id} in the background. linux_job shows its status and output. It ends after $seconds seconds at the latest, and when Backstage or its Linux is closed.",
                data = JSONObject().put("job", job.id))
        }
        val server = phone?.let { PhoneCommandServer(ctx, it, CoroutineScope(currentCoroutineContext())) }
        val result = execute(null, server)
        val head = if (result.timedOut) "Ended after $seconds seconds (timeout). Run long work with background=true. Output so far:" else "Exit code ${result.exitCode}"
        val screen = if (server?.usedScreen == true) screenNow(ctx) else ""
        ToolResult(head + "\n" + result.output.ifEmpty { "(no output)" } + screen, isError = !result.ok,
            data = JSONObject().put("exit_code", result.exitCode).put("timed_out", result.timedOut).put("truncated", result.truncated))
    }

    /** The command's phone calls numbered the elements again, so the agent gets the listing its next action refers to. */
    private suspend fun screenNow(ctx: ToolContext): String {
        val exec = ctx.currentTarget?.let { (ctx as? PeekableContext)?.peek(it) } ?: return ""
        if (ctx.screenTurns != null) return "\n\nThe command used the screen. Call get_screen before you act on it."
        return try { "\n\nThe command used the screen. It shows:\n" + Observe.fullObservation(ctx, exec).text }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) { "\n\nThe command used the screen. Call get_screen before you act on it." }
    }

    companion object {
        /** A question to the user shows the whole command, so it must stay readable. */
        const val MAX_COMMAND = 4_000
        const val MAX_OUTPUT = 28_000
    }
}

/** Looks after the background jobs of this chat. */
class LinuxJobTool(private val linux: LinuxAccess, private val jobs: LinuxJobs = LinuxJobs.shared, private val now: () -> Long = System::currentTimeMillis) : Tool {
    override val name = "linux_job"
    override val description = "Background jobs started with linux_shell in this chat: action=status lists them (or one, with id), output shows what a job printed so far, stop ends it."
    override val schema = Schema.obj(
        "action" to Schema.enum("What to do", "status", "output", "stop"),
        "id" to Schema.str("The job's id, e.g. job-1a2b3c; needed for output and stop"),
        required = listOf("action"),
    )
    override val targets = emptySet<TargetKind>()
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val chat = com.eggman.backstage.linux.LinuxWorkspace.folder(ctx.taskRequest?.attachments?.get(com.eggman.backstage.agent.AgentControllerImpl.THREAD_KEY))
        val all = jobs.list(chat)
        val id = args.optString("id")
        val job = id?.let { wanted ->
            jobs.get(chat, wanted) ?: return ToolResult.error("There is no job “$wanted” in this chat. " + if (all.isEmpty()) "No jobs are known." else "Known: ${all.joinToString { it.id }}")
        }
        return when (val action = args.string("action")) {
            "status" -> ToolResult((job?.let(::listOf) ?: all).joinToString("\n") { line(it) }.ifEmpty { "No background jobs in this chat." })
            "output" -> {
                val one = job ?: throw ToolArgumentException("id is needed for output")
                val text = try { one.output() } catch (e: LinuxFileError) { return ToolResult.error(e.message.orEmpty()) }
                ToolResult(line(one) + "\n" + text.ifEmpty { "(no output so far)" })
            }
            "stop" -> {
                val one = job ?: throw ToolArgumentException("id is needed for stop")
                one.stop()
                ToolResult(line(one))
            }
            else -> throw ToolArgumentException("action must be status, output or stop, not “$action”")
        }
    }

    private fun line(job: LinuxJobs.Job): String {
        val state = when (job.state) {
            LinuxJobs.State.RUNNING -> "running"
            LinuxJobs.State.FINISHED -> "finished with exit code ${job.exitCode}"
            LinuxJobs.State.TIMED_OUT -> "ended by its timeout"
            LinuxJobs.State.STOPPED -> "stopped"
            LinuxJobs.State.FAILED -> "failed"
        }
        val command = job.command.lineSequence().first().let { if (it.length > 100 || '\n' in job.command) it.take(100) + "…" else it }
        return "${job.id}: $state, ${((job.endedMs ?: now()) - job.startedMs) / 1_000} s: $command"
    }
}

/** What the agent's Linux is and where it may work. */
class LinuxStatusTool(private val linux: LinuxAccess, private val jobs: LinuxJobs = LinuxJobs.shared) : Tool {
    override val name = "linux_status"
    override val description = "Show the phone's Linux: distribution, user, free space, this chat's workspace folder, the phone folders it can use with their rules, and background jobs."
    override val schema = Schema.obj()
    override val targets = emptySet<TargetKind>()
    override val guarded = true
    override val offered get() = linux.offered

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = linuxResult {
        val session = linux.open(ctx)
        val id = session.shell.containerId
        val facts = session.shell.run("(. /etc/os-release 2>/dev/null; echo \"System: \${PRETTY_NAME:-unknown}, \$(uname -m)\")\n" +
            "echo \"User: \$(id -un 2>/dev/null || id -u), home \$HOME\"\ndf -Ph \"\$HOME\" 2>/dev/null | awk 'NR==2 {print \"Free space: \" \$4 \" of \" \$2}'", timeoutSeconds = 60)
        val container = session.host.containers().firstOrNull { it.id == id }
        val base = "${session.workspace.home}/backstage"
        ToolResult(buildString {
            append("Container: ").append(container?.name ?: id).append('\n')
            append(facts.output).append('\n')
            append("Mode: ").append(if (session.host.privileged) "Android's shell user (uid 2000), shown as root" else "the app's own user, shown as root").append('\n')
            append("Workspace of this chat: ").append(session.workspace.path).append('\n')
            append("For all chats: $base/shared, $base/memory (your notes), $base/skills (copies of the enabled skills, read only)\n")
            val storage = session.host.storagePath(id)
            val folders = session.host.folders(id)
            if (storage != null) append("Phone storage: ").append(storage).append('\n')
            folders.forEach { append("Phone folder “").append(it.name).append("”: ").append(it.path).append(if (it.granted) "" else " (access was withdrawn)").append('\n') }
            if (storage == null && folders.isEmpty()) append("Phone folders: none. The user can add one on Backstage's Linux page.\n")
            session.settings.folderRules.forEach { (path, rule) -> append("Rule for ").append(path).append(": ").append(rule.name.lowercase().replace('_', ' ')).append('\n') }
            append("Commands: ").append(if (ctx.autoApproves { session.settings.autoApprove }) "run without a question" else "the user is asked each time").append('\n')
            append("Phone functions in scripts (phone help): ").append(if (session.settings.phoneCommands && ctx.phoneTools != null) "yes" else "no").append('\n')
            append("Background jobs: ").append(jobs.list(session.chat).count { it.state == LinuxJobs.State.RUNNING }).append(" running")
        })
    }
}
