package com.eggman.backstage.tools

import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.linux.FolderGuard
import com.eggman.backstage.linux.LinuxFileError
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.LinuxUnavailable
import com.eggman.backstage.linux.LinuxWorkspace

/** The user's settings for the agent's Linux tools, read again for every call. */
data class LinuxSettings(
    val enabled: Boolean = true,
    val autoApprove: Boolean = false,
    val container: String = "",
    val phoneCommands: Boolean = true,
    val folderRules: Map<String, FolderRule> = emptyMap(),
    val folderTrash: Boolean = true,
)

/** What all Linux tools share: the container, the chat's workspace, and who has to approve what. */
class LinuxAccess(
    private val host: () -> LinuxHost? = { LinuxHosts.current },
    private val settings: () -> LinuxSettings = {
        Backstage.environment.settings.run {
            LinuxSettings(linuxTools, linuxAutoApprove, linuxContainer, linuxPhoneCommands, folderRules, folderTrash)
        }
    },
) {
    val offered: Boolean get() = runCatching { host().let { it != null && !(PLAY_DISTRIBUTION && it.privileged) } && settings().enabled }.getOrDefault(false)

    /** Linux for one tool call. */
    class Session(val host: LinuxHost, val shell: LinuxShell, val workspace: LinuxWorkspace, val chat: String, val settings: LinuxSettings) {
        /** Asks before something that is not free for the agent; null when it may go on. */
        suspend fun approve(ctx: ToolContext, question: String): ToolResult? = ctx.approveOrRefuse(visible(question)) { settings.autoApprove }

        /**
         * The file or folder [argument] names, for reading. The second value is the refusal, when the place is not one
         * of the agent's own folders and the user did not agree.
         */
        suspend fun readable(ctx: ToolContext, argument: String, action: String): Pair<LinuxWorkspace.Place, ToolResult?> {
            val place = workspace.place(shell, argument)
            return place to if (place.readable) null else approve(ctx, "$action in Linux${identity()}?\n\n${place.path}")
        }

        /** Null when [place] may be written, else the refusal. [detail] shows the user what is written. */
        suspend fun refuseWrite(ctx: ToolContext, place: LinuxWorkspace.Place, action: String, detail: String): ToolResult? {
            if (place.inSkills) return ToolResult.error("Not done: the skills folder is a copy that Backstage replaces. Copy the file into the workspace and change it there.")
            FolderGuard.problem(shell, place.path, FolderGuard.Change.WRITE, settings.folderRules)?.let { return ToolResult.error("Not done: $it") }
            // What a stranger's message caused must not reach other chats without a person's decision.
            if (place.inChat || place.inCommon && !UntrustedTasks.untrusted(ctx.taskRequest)) return null
            return approve(ctx, "$action in Linux${identity()}?\n\n${place.path}\n\n$detail")
        }

        /** Writes [content] to [place]; what a “No deleting” folder loses by it goes to the Trash first. Returns a note about that. */
        suspend fun write(place: LinuxWorkspace.Place, content: ByteArray): String {
            val kept = try { FolderGuard.keep(shell, place.path, settings.folderRules, settings.folderTrash) }
                catch (e: LinuxUnavailable) { throw ToolFailure("Not done: ${e.message}") }
            kept.problem?.let { throw ToolFailure("Not done: $it") }
            shell.write(place.path, content)
            return if (kept.copied) ". The earlier content is in the Trash" else ""
        }

        fun identity() = if (host.privileged) ", as Android's shell user" else ""
    }

    suspend fun open(ctx: ToolContext): Session {
        val now = settings()
        if (!now.enabled) throw ToolFailure("Linux tools are switched off in Backstage settings.")
        val linux = host()
        if (PLAY_DISTRIBUTION && linux?.privileged == true) throw ToolFailure("Linux is not available to the agent in this mode.")
        try {
            val shell = LinuxShell.open(linux, now.container)
            val thread = ctx.taskRequest?.attachments?.get(AgentControllerImpl.THREAD_KEY)
            val workspace = LinuxWorkspace.open(shell, thread, ctx.services.skills, now.phoneCommands && ctx.phoneTools != null)
            return Session(requireNotNull(linux), shell, workspace, LinuxWorkspace.folder(thread), now)
        } catch (e: LinuxUnavailable) {
            throw ToolFailure(e.message ?: "Linux is not available.")
        }
    }

    companion object {
        /** Characters of file content a question shows; longer content is announced by its size. */
        const val SHOWN_CONTENT = 3_000

        /** Text for a question to the user: characters that are invisible or change the reading order are written out. */
        fun visible(text: String): String = buildString {
            var i = 0
            while (i < text.length) {
                val c = text.codePointAt(i)
                val hidden = when (Character.getType(c).toByte()) {
                    Character.CONTROL -> c != '\n'.code && c != '\t'.code
                    Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> true
                    else -> false
                }
                if (hidden) append("‹U+%04X›".format(c)) else appendCodePoint(c)
                i += Character.charCount(c)
            }
        }

        fun shown(content: String): String = when {
            content.isEmpty() -> "(empty)"
            content.length <= SHOWN_CONTENT -> content
            else -> "(${content.length} characters, too long to show here)"
        }
    }
}

/** Runs [block]; a file problem in Linux becomes an answer the model can act on. */
internal suspend fun linuxResult(block: suspend () -> ToolResult): ToolResult =
    try { block() } catch (e: LinuxFileError) { ToolResult.error(e.message ?: "The file cannot be used.") }
