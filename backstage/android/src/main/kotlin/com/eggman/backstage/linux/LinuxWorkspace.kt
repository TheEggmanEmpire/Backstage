package com.eggman.backstage.linux

import com.eggman.backstage.skills.SkillStore
import com.eggman.backstage.tools.ToolArgumentException
import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64

/**
 * The agent's folders in Linux: one per chat ([path]) and, for all chats, shared (exchange between chats), skills (a copy
 * of the enabled skills) and memory (the agent's own notes). They are created when a chat first uses Linux.
 */
class LinuxWorkspace private constructor(val home: String, val path: String, private val common: Set<String>) {
    /**
     * A path with all its links resolved. Which folder it is in is decided by the resolved path, so a link in the
     * workspace cannot make another place look like a part of it.
     */
    inner class Place internal constructor(val path: String) {
        private fun within(folder: String) = path == folder || path.startsWith("$folder/")
        private fun withinCommon(name: String) = "$home/backstage/$name".let { it in common && within(it) }

        /** The agent's own folders: reading them needs no question. */
        val readable: Boolean get() = within(this@LinuxWorkspace.path) || COMMON.any(::withinCommon)
        val inChat: Boolean get() = within(this@LinuxWorkspace.path)
        /** What is written here is seen by other chats. */
        val inCommon: Boolean get() = withinCommon("shared") || withinCommon("memory")
        val inSkills: Boolean get() = within("$home/backstage/skills")
    }

    /** Where a tool's path argument leads; relative paths start in [path], "~" is the Linux user's home. */
    suspend fun place(shell: LinuxShell, argument: String): Place {
        if (argument.length > MAX_PATH) throw ToolArgumentException("The path is longer than $MAX_PATH characters")
        if (argument.any { it.isISOControl() }) throw ToolArgumentException("The path must not contain control characters")
        val full = when {
            argument.startsWith("/") -> argument
            argument == "~" -> home
            argument.startsWith("~/") -> home + argument.drop(1)
            else -> "$path/$argument"
        }
        val result = shell.run("r=\$(readlink -m -- ${LinuxShell.quote(full)} && printf x) && printf %s \"\$r\" | base64 -w 0", timeoutSeconds = 60)
        val real = if (result.ok) decode(result.output)?.removeSuffix("x")?.removeSuffix("\n") else null
        if (real == null || !real.startsWith("/")) throw ToolFailure("“$argument” cannot be resolved in Linux: ${result.output.take(200)}")
        if (real.any { it.isISOControl() }) throw ToolFailure("“$argument” leads to a file whose name has control characters. Rename it first.")
        return Place(real)
    }

    companion object {
        private const val MAX_PATH = 1_000
        private val COMMON = listOf("shared", "skills", "memory")
        private val opening = Mutex()
        private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val MEMORY_README = "This folder is for notes the agent writes itself, as files.\n" +
            "The memories saved about the user are not here: use the tools memory_save and memory_search.\n"

        /** The folder name of a chat. */
        fun folder(thread: String?): String =
            thread?.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }?.take(80)?.ifEmpty { null } ?: "default"

        /** The workspace of [thread], created or brought up to date. [phone]: with the "phone" program. */
        suspend fun open(shell: LinuxShell, thread: String?, skills: SkillStore?, phone: Boolean): LinuxWorkspace = opening.withLock {
            val chat = folder(thread)
            // A link in place of one of these folders leads to files that are not Backstage's own, so nothing is written behind it.
            val script = "h=\$(pwd -P) && b=\"\$h/backstage\" || exit 1\n" +
                "own() { [ ! -L \"\$b\$1\" ] && { [ -d \"\$b\$1\" ] || mkdir \"\$b\$1\"; }; }\n" +
                "for d in '' /chats /chats/$chat; do own \"\$d\" || { [ ! -L \"\$b\$d\" ] || printf '@link %s\\n' \"\$(printf %s \"\$b\$d\" | base64 -w 0)\"; exit 1; }; done\n" +
                "for d in shared skills memory .bin; do own \"/\$d\"; done\n" +
                "[ -L \"\$b/memory\" ] || ( set -C; printf %s ${LinuxShell.quote(MEMORY_README)} > \"\$b/memory/README.md\" ) 2>/dev/null\n" +
                "find ${LinuxShell.RUN} -maxdepth 1 \\( -name '*.out' -o -name '*.old' -o -name '*.head' -o -name '*.end' \\) -mmin +1440 -delete 2>/dev/null\n" +
                "printf '@home %s\\n' \"\$(printf %s \"\$h\" | base64 -w 0)\"\n" +
                "for d in chats/$chat ${COMMON.joinToString(" ")}; do [ \"\$(readlink -f -- \"\$b/\$d\")\" != \"\$b/\$d\" ] || printf '@real %s\\n' \"\$d\"; done\n" +
                "[ ! -x \"\$b/.bin/phone\" ] || [ -L \"\$b/.bin/phone\" ] || printf '@phone %s\\n' \"\$(sha256sum < \"\$b/.bin/phone\" | cut -d ' ' -f 1)\"\n" +
                "printf '@skills %s\\n' \"\$(head -c 100 \"\$b/skills/.version\" 2>/dev/null)\""
            val result = shell.run(script, timeoutSeconds = 120)
            val facts = result.output.lines().filter { it.startsWith("@") }.groupBy({ it.substringBefore(' ') }, { it.substringAfter(' ', "").trim() })
            facts["@link"]?.firstOrNull()?.let(::decode)?.let { throw LinuxUnavailable("The folder $it in Linux is a link to another place. Remove the link first.") }
            val home = facts["@home"]?.firstOrNull()?.let(::decode)
            if (!result.ok || home == null) throw LinuxUnavailable("The chat's Linux folder cannot be created: ${result.output.take(300)}")
            val real = facts["@real"].orEmpty()
            val base = "$home/backstage"
            if ("chats/$chat" !in real) throw LinuxUnavailable("The chat's Linux folder $base/chats/$chat is a link to another place. Remove the link first.")
            if (phone && facts["@phone"]?.firstOrNull() != PhoneScript.digest) installPhone(shell)
            if (skills != null && "skills" in real) LinuxSkills(skills).copyTo(shell, "$base/skills", facts["@skills"]?.firstOrNull().orEmpty())
            LinuxWorkspace(home, "$base/chats/$chat", real.filter { it in COMMON }.mapTo(HashSet()) { "$base/$it" })
        }

        /**
         * Puts the "phone" program into its folder as a new file, so that a link in its place is replaced and not followed.
         * Each command checks the program before it uses it ([PhoneCommandServer.SETUP]) and says so when this failed.
         */
        private suspend fun installPhone(shell: LinuxShell) {
            val id = LinuxShell.newId()
            val fresh = "${LinuxShell.RUN}/$id.phone"
            try {
                shell.write(fresh, PhoneScript.text.toByteArray())
                shell.run("d=\"\$(pwd -P)/backstage/.bin\"; p=\"\$d/phone\"; [ \"\$(readlink -f -- \"\$d\")\" = \"\$d\" ] || exit 1\n" +
                    "[ ! -L \"\$p\" ] || rm -f -- \"\$p\"\n[ ! -d \"\$p\" ] || exit 1\n" +
                    "cp $fresh \"\$d/.phone.$id\" && chmod 755 \"\$d/.phone.$id\" && mv -f -- \"\$d/.phone.$id\" \"\$p\" || { rm -f -- \"\$d/.phone.$id\"; exit 1; }", timeoutSeconds = 60)
            } finally {
                withContext(NonCancellable) { runCatching { shell.run("rm -f $fresh", timeoutSeconds = 20) } }
            }
        }

        /** Removes the folder of [thread] from every installed Linux, and ends its background jobs. */
        suspend fun delete(host: LinuxHost, thread: String) {
            val chat = folder(thread)
            LinuxJobs.shared.stopAll(chat)
            host.containers().filter { it.installed }.forEach { container ->
                // From inside the real chats folder: a link on the way there would lead to somebody else's files.
                LinuxShell(host, container.id).run("d=\"\$(pwd -P)/backstage/chats\"; cd -P -- \"\$d\" 2>/dev/null && [ \"\$(pwd -P)\" = \"\$d\" ] && rm -rf -- \"./$chat\"", timeoutSeconds = 300)
            }
        }

        /** [delete] for a chat the user removed; without Linux there is nothing to do. */
        fun deleteLater(thread: String) {
            val host = LinuxHosts.current ?: return
            background.launch {
                try { delete(host, thread) } catch (c: CancellationException) { throw c } catch (_: Exception) { }
            }
        }

        private fun decode(text: String): String? = runCatching { String(Base64.getDecoder().decode(text.trim())) }.getOrNull()?.ifEmpty { null }
    }
}
