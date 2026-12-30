package com.eggman.backstage.files

import com.eggman.backstage.linux.LinuxFileError
import com.eggman.backstage.linux.LinuxShell

/** Where a chat's files live inside Linux: `$HOME/backstage/chats/<chat>`, the chat's workspace. */
class LinuxExchange(private val shell: LinuxShell, private val chat: String) {
    /** A path in Linux with every link and `..` resolved. [own]: inside the chat's workspace, which counts only where it is a real folder, not a link. */
    data class Place(val path: String, val own: Boolean, val exists: Boolean, val directory: Boolean)

    /**
     * What [path] means: absolute, below `~`, or relative to the workspace; without a path the workspace itself. The
     * last part may be missing yet. [name] is added when the place is a folder.
     */
    suspend fun place(path: String?, name: String?): Place {
        require(chat.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid chat name" }
        val result = shell.run(
            """
            w="${'$'}HOME/backstage/chats/"${LinuxShell.quote(chat)}
            mkdir -p -- "${'$'}w" || exit 1
            p=${LinuxShell.quote(path.orEmpty())}
            n=${LinuxShell.quote(name.orEmpty())}
            case "${'$'}p" in "") p="${'$'}w" ;; "~") p="${'$'}HOME" ;; "~/"*) p="${'$'}HOME/${'$'}{p#"~/"}" ;; /*) ;; *) p="${'$'}w/${'$'}p" ;; esac
            if [ -n "${'$'}n" ] && { [ -d "${'$'}p" ] || [ "${'$'}{p%/}" != "${'$'}p" ]; }; then p="${'$'}{p%/}/${'$'}n"; fi
            w=${'$'}(realpath -- "${'$'}w") && p=${'$'}(realpath -m -- "${'$'}p" 2>/dev/null || readlink -f -- "${'$'}p") || { echo 'No such folder'; exit 1; }
            h=${'$'}(realpath -- "${'$'}HOME")
            own=0; case "${'$'}p" in "${'$'}h/backstage/chats/"${LinuxShell.quote(chat)}/*) own=1 ;; esac
            e=0; [ ! -e "${'$'}p" ] || e=1
            d=0; [ ! -d "${'$'}p" ] || d=1
            printf '%s\n%s' "${'$'}own${'$'}e${'$'}d" "${'$'}p"
            """.trimIndent(),
            timeoutSeconds = 30, maxOutput = 10_000,
        )
        val flags = result.output.substringBefore('\n')
        val resolved = result.output.substringAfter('\n', "")
        if (!result.ok || !flags.matches(Regex("[01]{3}")) || !resolved.startsWith("/"))
            throw LinuxFileError("${path ?: "The chat's folder"}: ${result.output.trim().take(300).ifEmpty { "cannot be resolved in Linux" }}")
        return Place(resolved, flags[0] == '1', flags[1] == '1', flags[2] == '1')
    }
}
