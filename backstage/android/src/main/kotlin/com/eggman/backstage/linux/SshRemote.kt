package com.eggman.backstage.linux

import com.eggman.backstage.data.Computer
import java.util.Base64

/** The scripts of [SshClient]: the one that starts the client in the container and the ones for the other computer. */
internal object SshRemote {
    const val NO_CLIENT = "backstage-ssh-missing"
    /** Follows on stderr only when the client itself failed, then its own log. */
    const val CLIENT_ERROR = "backstage-ssh-client-error:"
    const val MAX_PATH = 1_000
    /** cmd.exe, the usual login shell of an SSH server on Windows, takes no longer command line. */
    const val MAX_WINDOWS_LINE = 8_000

    // ---- in the container ----------------------------------------------------------------------------

    /**
     * Writes the private files and runs `ssh` for [remote]. The client reads only the settings written here, accepts only
     * the stored host keys and gets a password or passphrase from a helper that prints a private file.
     */
    fun client(c: Computer, remote: String, merge: Boolean): String {
        val key = c.privateKey.isNotBlank()
        val secret = if (key) c.passphrase else c.password
        fun file(name: String, content: String) = "printf %s ${LinuxShell.quote(content)} > \"\$d/$name\" || exit 98\n"
        return buildString {
            append("command -v ssh >/dev/null 2>&1 || { echo $NO_CLIENT >&2; exit 97; }\n")
            append("d=\$backstage_dir; umask 077; mkdir \"\$d\" || exit 98\n")
            append(file("known_hosts", c.knownHosts.trim() + "\n"))
            append("printf %s ${LinuxShell.quote(config(c, key, secret.isNotEmpty()))} | sed \"s|@DIR@|\$d|g\" > \"\$d/config\" || exit 98\n")
            if (key) append(file("key", c.privateKey.replace("\r", "").trim() + "\n"))
            if (secret.isNotEmpty()) {
                append(file("secret", secret + "\n"))
                append("printf '#!/bin/sh\\nexec cat \"%s/secret\"\\n' \"\$d\" > \"\$d/askpass\" && chmod 700 \"\$d/askpass\" || exit 98\n")
                // Clients older than 8.4 ask the helper only when DISPLAY is set and no terminal is there.
                append("export SSH_ASKPASS=\"\$d/askpass\" SSH_ASKPASS_REQUIRE=force DISPLAY=\"\${DISPLAY:-:0}\"\n")
            }
            append("unset SSH_AUTH_SOCK\n")
            append("ssh -F \"\$d/config\" -E \"\$d/log\" -p ${c.port} -l ${LinuxShell.quote(c.user)} -- ${LinuxShell.quote(SshTarget.host(c.host))} ${LinuxShell.quote(remote)}")
            append(if (merge) " 2>&1\n" else "\n")
            append("rc=\$?\n[ \$rc -ne 255 ] || [ ! -s \"\$d/log\" ] || { echo; echo '$CLIENT_ERROR'; tail -c 2000 \"\$d/log\"; } >&2\nexit \$rc")
        }
    }

    private fun config(c: Computer, key: Boolean, asks: Boolean): String = listOf(
        "Host *",
        "StrictHostKeyChecking yes", "UserKnownHostsFile @DIR@/known_hosts", "GlobalKnownHostsFile /dev/null",
        "UpdateHostKeys no", "VerifyHostKeyDNS no", "CheckHostIP no",
        "IdentityAgent none", "IdentitiesOnly yes", if (key) "IdentityFile @DIR@/key" else "IdentityFile none",
        "PubkeyAuthentication ${if (key) "yes" else "no"}",
        "PreferredAuthentications ${if (key) "publickey" else "password,keyboard-interactive"}",
        "NumberOfPasswordPrompts 1", "BatchMode ${if (asks) "no" else "yes"}",
        "ConnectTimeout 15", "ConnectionAttempts 1", "ServerAliveInterval 15", "ServerAliveCountMax 4",
        "ForwardAgent no", "ForwardX11 no", "ClearAllForwardings yes", "PermitLocalCommand no",
        "ControlMaster no", "ControlPath none", "RequestTTY no", "LogLevel ERROR",
    ).joinToString("\n", postfix = "\n")

    /** The client's own [log] in words the user and the model can act on. */
    fun failure(log: String): ComputerError {
        val last = log.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList().takeLast(3).joinToString(" ").take(400)
        return when {
            "HOST IDENTIFICATION HAS CHANGED" in log || "Host key verification failed" in log || "host key is known" in log ->
                ComputerError("Refused: the computer did not show the host key the user confirmed. It may have been reinstalled, or another machine answers in its place. " +
                    "Nothing was sent. Only the user can check and confirm the key, with Connect in Backstage's settings under Computers & devices.", hostKey = true)
            "incorrect passphrase" in log || "error in libcrypto" in log || "invalid format" in log ->
                ComputerError("The private key could not be opened: check the key and its passphrase in Backstage's settings under Computers & devices.")
            "Permission denied" in log || "Too many authentication failures" in log ->
                ComputerError("The computer refused the sign-in: check the user name and the password, or the key and its passphrase, in Backstage's settings under Computers & devices.")
            "closed by remote host" in log || "not responding" in log || "Broken pipe" in log || "Connection reset" in log ->
                ComputerError("The connection was lost. What was started may still have an effect: check before trying again. $last")
            else -> ComputerError("The computer cannot be reached: $last")
        }
    }

    // ---- on macOS and Linux --------------------------------------------------------------------------

    /** Reads [path] in any login shell: the script has no single quote, and the path is spelled in octal. */
    fun posixRead(path: String, offset: Long, limit: Int, mark: String): String = posix(path,
        "[ -e \"\$p\" ] || { echo \"No such file\" >&2; exit 44; }; [ -f \"\$p\" ] || { echo \"Not a regular file\" >&2; exit 44; }; " +
            "[ -r \"\$p\" ] || { echo \"Permission denied\" >&2; exit 44; }; " +
            "s=\$(wc -c < \"\$p\") || exit 44; echo \"$mark \"\$s; tail -c +${offset + 1} \"\$p\" | head -c $limit")

    /**
     * The content goes to a file next to [path] first. An existing file is changed in place, so it keeps its owner and
     * permissions and a link its target; a copy of its old content is put back when that fails.
     */
    fun posixWrite(path: String, size: Int, mark: String): String = posix(path,
        "[ ! -d \"\$p\" ] || { echo \"Is a directory\" >&2; exit 44; }; d=\$(dirname \"\$p\"); mkdir -p \"\$d\" || exit 44; " +
            "t=\"\$d/.backstage-$mark\"; s=\"\$t.old\"; trap \"rm -f \\\"\\\$t\\\"\" EXIT; cat > \"\$t\" || exit 44; " +
            "[ \$(wc -c < \"\$t\") -eq $size ] || { echo \"The file did not arrive completely\" >&2; exit 44; }; " +
            "if [ ! -e \"\$p\" ]; then mv \"\$t\" \"\$p\" || exit 44; echo $mark; exit 0; fi; " +
            "[ -f \"\$p\" ] || { echo \"Not a regular file\" >&2; exit 44; }; " +
            "same() { if command -v cmp >/dev/null 2>&1; then cmp -s \"\$1\" \"\$2\"; else [ \$(wc -c < \"\$1\") -eq \$(wc -c < \"\$2\") ]; fi; }; " +
            "(umask 077; cp \"\$p\" \"\$s\") || { rm -f \"\$s\"; echo \"The file was not changed: there is no copy of its old content\" >&2; exit 44; }; " +
            "if cat \"\$t\" > \"\$p\" && same \"\$t\" \"\$p\"; then rm -f \"\$s\"; echo $mark; exit 0; fi; " +
            "if same \"\$s\" \"\$p\" || { cat \"\$s\" > \"\$p\" && same \"\$s\" \"\$p\"; }; then rm -f \"\$s\"; echo \"The file could not be replaced and has its old content\" >&2; " +
            "else echo \"The file could not be replaced and is damaged. Its old content is in \$s\" >&2; fi; exit 44")

    private fun posix(path: String, script: String): String {
        val name = if (path.startsWith("/") || path.startsWith("~/")) path else "./$path"
        val home = name.startsWith("~/")
        val octal = (if (home) name.drop(2) else name).toByteArray().joinToString("") { "\\%03o".format(it.toInt() and 0xff) }
        return "exec sh -c '" + (if (home) "p=\$HOME/" else "p=") + "\$(printf \"$octal\"); $script'"
    }

    // ---- on Windows ----------------------------------------------------------------------------------

    fun powershell(script: String): String {
        val line = "powershell.exe -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand " +
            Base64.getEncoder().encodeToString((WINDOWS_START + script).toByteArray(Charsets.UTF_16LE))
        if (line.length > MAX_WINDOWS_LINE) throw ComputerError("This is too long for a command line on Windows. Write a .ps1 file with computer_write_file and run that.")
        return line
    }

    private const val WINDOWS_START = "\$ProgressPreference='SilentlyContinue';try{[Console]::OutputEncoding=New-Object Text.UTF8Encoding \$false}catch{}\n"

    /** Hands on the exit code of the last program, or 1 when the last command failed. */
    fun windowsCommand(command: String): String = "$command\n\$bsOk=\$?;if(\$bsOk){exit 0};if(\$LASTEXITCODE){exit \$LASTEXITCODE};exit 1"

    private val CLIXML = Regex("(?:#< CLIXML\\s*)?<Objs [^>]*>(.*?)</Objs>", RegexOption.DOT_MATCHES_ALL)
    private val CLIXML_TEXT = Regex("<S S=\"(?:Error|Warning)\">(.*?)</S>", RegexOption.DOT_MATCHES_ALL)
    private val CLIXML_CHAR = Regex("_x([0-9A-Fa-f]{4})_")

    /** Windows PowerShell writes its errors as XML when it is not run in a console: back to the text a console shows. */
    fun windowsOutput(text: String): String = CLIXML.replace(text) { all ->
        val errors = CLIXML_TEXT.findAll(all.groupValues[1]).joinToString("") { it.groupValues[1] }
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        CLIXML_CHAR.replace(errors) { it.groupValues[1].toInt(16).toChar().toString() }
    }.replace("\r\n", "\n").trimEnd()

    fun windowsRead(path: String, offset: Long, limit: Int, mark: String): String = windowsFile(path,
        "\$f=[IO.File]::Open(\$p,'Open','Read','ReadWrite');try{\$n=\$f.Length;[void]\$f.Seek($offset,'Begin')\n" +
            "\$b=New-Object byte[] ([Math]::Max(0,[Math]::Min($limit,\$n-$offset)));\$t=0\n" +
            "while(\$t -lt \$b.Length){\$r=\$f.Read(\$b,\$t,\$b.Length-\$t);if(\$r -le 0){break};\$t+=\$r}}finally{\$f.Close()}\n" +
            "[Console]::Out.Write(\"$mark \$n`n\"+[Convert]::ToBase64String(\$b,0,\$t))")

    fun windowsWrite(path: String, size: Int, mark: String): String = windowsFile(path,
        "\$b=[Convert]::FromBase64String([Console]::In.ReadToEnd())\n" +
            "if(\$b.Length -ne $size){throw 'The file did not arrive completely'}\n" +
            "[void][IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName(\$p));\$o=\$null\n" +
            "if([IO.File]::Exists(\$p)){\$o=\"\$p.$mark\";[IO.File]::Copy(\$p,\$o)}\n" +
            "try{[IO.File]::WriteAllBytes(\$p,\$b)}catch{\$e=\$_;if(\$o){try{[IO.File]::WriteAllBytes(\$p,[IO.File]::ReadAllBytes(\$o))}" +
            "catch{throw \"The file may be damaged. Its old content is in \$o\"};[IO.File]::Delete(\$o)};throw \$e}\n" +
            "if(\$o){[IO.File]::Delete(\$o)}\n" +
            "[Console]::Out.Write('$mark')")

    private fun windowsFile(path: String, script: String): String {
        val name = if (path.startsWith("~/") || path.startsWith("~\\")) path.drop(2) else path
        return "try{\$p=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('${Base64.getEncoder().encodeToString(name.toByteArray())}'))\n" +
            "\$p=[IO.Path]::GetFullPath([IO.Path]::Combine(\$HOME,\$p))\n$script;exit 0}catch{[Console]::Error.WriteLine(\$_.Exception.GetBaseException().Message);exit 44}"
    }
}
