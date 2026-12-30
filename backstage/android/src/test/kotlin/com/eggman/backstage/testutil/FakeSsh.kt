package com.eggman.backstage.testutil

import com.eggman.backstage.linux.LinuxHost
import java.io.File

/**
 * A Linux whose first `ssh` and `ssh-keyscan` are stand-ins. `ssh` records its arguments, environment and private files in
 * [seen], then runs the remote command with /bin/sh and [remoteHome] as home, or does what [mode] says.
 */
class FakeSsh(private val root: File) {
    val remoteHome = File(root, "remote home").apply { mkdirs() }
    private val seenDir = File(root, "seen").apply { mkdirs() }
    private val bin = File(root, "bin").apply { mkdirs() }
    val local = LocalLinuxHost(root)
    /** Hides every SSH client, also one this machine has. */
    @Volatile var installed = true

    val host: LinuxHost = object : LinuxHost by local {
        override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output {
            val path = if (installed) "export PATH='${bin.path}':\"\$PATH\"\n" else "export PATH='${File(root, "bare").path}'\n"
            return local.run(containerId, path + script, timeoutSeconds)
        }
    }

    init {
        File(root, "mode").writeText("run")
        script("ssh", """
s='${seenDir.path}'
printf '%s\n' "${'$'}@" > "${'$'}s/arguments"
env > "${'$'}s/environment"
[ "${'$'}1" = -F ] && d=${'$'}(dirname "${'$'}2") && log=${'$'}4 || exit 90
ls -ld "${'$'}d" | cut -c1-10 > "${'$'}s/rights"; ls -l "${'$'}d" | cut -c1-10 >> "${'$'}s/rights"
echo "${'$'}d" > "${'$'}s/directory"
for f in config known_hosts key; do rm -f "${'$'}s/${'$'}f"; [ ! -e "${'$'}d/${'$'}f" ] || cat "${'$'}d/${'$'}f" > "${'$'}s/${'$'}f"; done
[ -z "${'$'}SSH_ASKPASS" ] || "${'$'}SSH_ASKPASS" "Password: " > "${'$'}s/secret"
for last; do :; done
mode=${'$'}(cat '${root.path}/mode')
[ "${'$'}mode" = run ] || { cat > /dev/null; printf '%s\n' "${'$'}mode" > "${'$'}log"; exit 255; }
cd '${remoteHome.path}' && HOME='${remoteHome.path}' exec /bin/sh -c "${'$'}last"
""")
        script("ssh-keyscan", "printf '%s\\n' \"\$@\" > '${seenDir.path}/scan'\ncat '${root.path}/scan' 2>/dev/null\n")
        // A Windows command line must not reach a real PowerShell of this machine.
        script("powershell.exe", "echo windows\n")
        val bare = File(root, "bare").apply { mkdirs() }
        for (name in listOf("sh", "bash", "setsid", "cat", "tail", "head", "rm", "mkdir", "chmod", "find", "sleep", "touch", "dd", "mv", "wc", "readlink", "dirname", "cp", "cmp", "base64"))
            listOf("/bin/$name", "/usr/bin/$name").map(::File).firstOrNull { it.exists() }?.let { java.nio.file.Files.createSymbolicLink(File(bare, name).toPath(), it.toPath()) }
    }

    private fun script(name: String, text: String) = File(bin, name).run { writeText("#!/bin/bash\n$text"); setExecutable(true) }

    /** Null runs the remote command; otherwise the client fails with this text in its log. */
    fun failWith(log: String?) = File(root, "mode").writeText(log ?: "run")
    fun scanAnswer(text: String) = File(root, "scan").writeText(text)
    fun seen(name: String): String = File(seenDir, name).let { if (it.exists()) it.readText() else "" }
    fun forget() { seenDir.listFiles().orEmpty().forEach { it.delete() } }
}
