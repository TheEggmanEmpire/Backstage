package com.eggman.backstage.linux

import com.eggman.backstage.data.FolderRule
import java.security.MessageDigest
import java.util.Base64

/**
 * Applies the user's folder rules ([com.eggman.backstage.data.Settings.folderRules]) to the agent's own Linux work.
 *
 * In the folders picked for Linux ([FolderPaths.PICKED]) the app serves every change itself and [PickedFolderGuard]
 * holds for every program. Storage that Linux reaches by path has no such gate: there [problem] guards the agent's file
 * tools, [keep] saves the content they replace, and [environment] guards the usual commands (rm, mv, cp, find -delete, ...). It prevents mistakes, it is no sandbox: a
 * program that deletes by itself (python, node, git), a redirection or a command called by its full path is not stopped.
 */
object FolderGuard {
    enum class Change { WRITE, DELETE }

    /**
     * Environment for a command, so that the rules hold for it: a PATH that starts with guarded versions of the commands
     * that delete or replace files. Empty when no rule concerns storage that Linux changes directly. Throws
     * [LinuxUnavailable] when the guarded commands cannot be set up, so that nothing runs without them.
     */
    suspend fun environment(shell: LinuxShell, rules: Map<String, FolderRule>, trash: Boolean): Map<String, String> {
        val direct = FolderPaths.canonicalRules(rules).filterKeys { !FolderPaths.picked(it) }
        if (direct.values.none { it != FolderRule.FULL }) return emptyMap()
        val script = FolderGuardCommands.script(direct, trash).toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(script).joinToString("") { "%02x".format(it) }
        val folder = "${LinuxShell.RUN}/guard-${hash.take(16)}"
        val result = shell.run(FolderGuardCommands.install(folder, hash, Base64.getEncoder().encodeToString(script)), timeoutSeconds = 60)
        val path = result.output.substringAfterLast(FolderGuardCommands.READY, "")
        if (!result.ok || path.isEmpty()) throw LinuxUnavailable("The folder rules could not be set up in Linux: ${result.output.take(200)}")
        return mapOf("PATH" to "$folder:$path")
    }

    /**
     * Why [path] may not be changed, or null. Links in the path are followed; for [Change.DELETE] the last part itself is
     * what goes away, even when it is a link. A relative path starts at the home folder, like the agent's commands.
     */
    suspend fun problem(shell: LinuxShell, path: String, change: Change, rules: Map<String, FolderRule>): String? {
        if (rules.values.none { it != FolderRule.FULL }) return null
        if ('\u0000' in path) return "The path must not contain NUL."
        val found = shell.run(FolderGuardCommands.resolve(path, follow = change == Change.WRITE), timeoutSeconds = 60)
        val real = found.output.takeIf { found.ok }
            ?.let { runCatching { String(Base64.getDecoder().decode(it.trim())) }.getOrNull() }?.takeIf { it.startsWith("/") }
            ?: return "Not done: the folder rules for $path could not be checked."
        return explain(real, change, rules)
    }

    /** [problem]: why the file must not be replaced. [copied]: its content is in the Trash. */
    data class Kept(val problem: String?, val copied: Boolean)

    /**
     * Before a file tool replaces the content of [path]: in a “No deleting” folder that Linux changes directly, the
     * content goes to the Trash first, as with the guarded commands. Without a complete copy the file must stay as it is.
     */
    suspend fun keep(shell: LinuxShell, path: String, rules: Map<String, FolderRule>, trash: Boolean): Kept {
        if ('\u0000' in path) return Kept("The path must not contain NUL.", false)
        val environment = environment(shell, rules, trash)
        if (environment.isEmpty()) return Kept(null, false)
        val result = shell.run("${FolderGuardCommands.KEEP} ${LinuxShell.quote(path)}", environment = environment, timeoutSeconds = 300)
        if (result.ok) return Kept(null, copied = result.output.isNotEmpty())
        val reason = result.output.removePrefix("${FolderGuardCommands.KEEP}: ").take(1_000).ifBlank { "$path: its content could not be kept" }
        return Kept("$reason. $ASK", false)
    }

    /** [problem] for a path without links. */
    internal fun explain(path: String, change: Change, rules: Map<String, FolderRule>): String? {
        if (FolderPaths.inTrash(path)) return "$path is in the Trash, which only the user empties. trash_list and trash_restore work with it."
        val match = FolderPaths.match(path, rules)
        return when {
            match?.rule == FolderRule.READ_ONLY -> "The user set ${match.root} to “${FolderRule.READ_ONLY.label}”: nothing in it may be changed. $ASK"
            change == Change.WRITE -> null
            match?.rule == FolderRule.KEEP -> "The user set ${match.root} to “${FolderRule.KEEP.label}”: $path must stay. $ASK"
            else -> FolderPaths.protectedBelow(path, rules)?.let { "$path contains $it, which the user protects against deleting. $ASK" }
        }
    }

    private const val ASK = "Do not try another way; tell the user, who can change this in Settings under “Folders and rules”."
}
