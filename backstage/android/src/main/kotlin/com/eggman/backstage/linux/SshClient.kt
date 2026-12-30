package com.eggman.backstage.linux

import com.eggman.backstage.data.Computer
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Runs commands on and moves files to and from the user's computers with the container's own OpenSSH client.
 *
 * Every call has a private folder with the client's settings, the confirmed host keys and the sign-in secret. The secrets
 * reach it through the connection of [LinuxProcess], never through process arguments, and the folder goes when the call ends.
 */
class SshClient(private val host: LinuxHost, private val containerId: String) {
    data class Result(val exitCode: Int, val output: String, val timedOut: Boolean, val truncated: Boolean)
    class File(val bytes: ByteArray, val size: Long)

    private class Ended(val exitCode: Int, val errors: String)

    /** Runs [command] with the user's own shell there (PowerShell on Windows). Its stdout and stderr come back as one text. */
    suspend fun run(computer: Computer, command: String, timeoutSeconds: Int, maxOutput: Int = 30_000): Result {
        val remote = if (computer.windows) SshRemote.powershell(SshRemote.windowsCommand(command)) else command
        val kept = KeptOutput(maxOutput)
        fun text() = kept.text().let { if (computer.windows) SshRemote.windowsOutput(it) else it }
        val process = open(computer, remote, merge = true)
        try {
            process.finishInput()
            val ended = withTimeoutOrNull(timeoutSeconds.coerceIn(1, LinuxShell.MAX_SECONDS) * 1_000L) {
                process.blocking { drain(process) { bytes, size -> kept.add(bytes, size); true } }
                ended(process)
            } ?: return Result(-1, text(), timedOut = true, truncated = kept.truncated)
            return Result(ended.exitCode, text(), timedOut = false, truncated = kept.truncated)
        } finally { process.close() }
    }

    /** At most [limit] bytes of the file [path] from [offset]. A path that is not absolute starts in the user's home folder. */
    suspend fun read(computer: Computer, path: String, offset: Long = 0, limit: Int = LinuxShell.MAX_FILE): File {
        require(offset >= 0 && limit in 1..LinuxShell.MAX_FILE)
        val mark = LinuxShell.newId()
        val script = if (computer.windows) SshRemote.powershell(SshRemote.windowsRead(path, offset, limit, mark)) else SshRemote.posixRead(path, offset, limit, mark)
        val most = (if (computer.windows) limit / 3 * 4 + 8 else limit) + NOISE
        val answer = transfer(computer, script, ByteArray(0), most)
        val start = indexOf(answer, "$mark ".toByteArray())
        val line = if (start < 0) -1 else indexOf(answer, "\n".toByteArray(), start)
        val size = if (line < 0) null else String(answer, start + mark.length + 1, line - start - mark.length - 1).trim().toLongOrNull()
        if (size == null) throw ComputerError("$path: unexpected answer from the computer")
        val body = answer.copyOfRange(line + 1, answer.size)
        val bytes = if (!computer.windows) body
            else runCatching { java.util.Base64.getMimeDecoder().decode(body) }.getOrElse { throw ComputerError("$path: unexpected answer from the computer") }
        if (bytes.size.toLong() != minOf(limit.toLong(), (size - offset).coerceAtLeast(0))) throw ComputerError("$path: the file did not arrive completely. Try again.")
        return File(bytes, size)
    }

    /** Creates or replaces the file [path] with [content]. The content has arrived completely before the file changes, and a copy of the old one is put back when that fails. */
    suspend fun write(computer: Computer, path: String, content: ByteArray) {
        require(content.size <= LinuxShell.MAX_FILE) { "The file is larger than ${LinuxShell.MAX_FILE / 1_048_576} MB" }
        val mark = LinuxShell.newId()
        val script = if (computer.windows) SshRemote.powershell(SshRemote.windowsWrite(path, content.size, mark)) else SshRemote.posixWrite(path, content.size, mark)
        val data = if (computer.windows) java.util.Base64.getEncoder().encode(content) else content
        if (indexOf(transfer(computer, script, data, NOISE), mark.toByteArray()) < 0) throw ComputerError("$path: the computer did not confirm that the file was written. Check it before trying again.")
    }

    /** The host keys the computer shows right now. They mean nothing until the user has compared and confirmed them. */
    suspend fun scan(computer: Computer): List<HostKey> {
        (SshTarget.hostProblem(computer.host) ?: if (computer.port in 1..65535) null else "The port must be between 1 and 65535.")?.let { throw ComputerError(it) }
        val out = LinuxShell(host, containerId).run("command -v ssh-keyscan >/dev/null || exit 97\n" +
            "ssh-keyscan -T 10 -p ${computer.port} -- ${LinuxShell.quote(SshTarget.host(computer.host))} 2>&1", timeoutSeconds = 45)
        if (out.exitCode == 97) throw missing()
        val keys = SshTarget.keys(computer, out.output)
        if (keys.isEmpty()) {
            val reason = out.output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty().take(300)
            throw ComputerError("${SshTarget.host(computer.host)} did not answer on port ${computer.port}. Check the address and that its SSH server is on. $reason".trim())
        }
        return keys
    }

    /** Installs the SSH client with the package manager of the container. */
    suspend fun install(): LinuxShell.Result = LinuxShell(host, containerId).run(INSTALL, timeoutSeconds = 900, maxOutput = 4_000)

    // ---- one call ----------------------------------------------------------------------------------

    private suspend fun transfer(computer: Computer, remote: String, data: ByteArray, most: Int): ByteArray {
        val process = open(computer, remote, merge = false)
        try {
            return withTimeoutOrNull(TRANSFER_MS) {
                val answer = java.io.ByteArrayOutputStream()
                process.blocking {
                    try { process.output.write(data); process.output.flush() } catch (_: IOException) { /* The end of the client says why. */ }
                    process.finishInput()
                    drain(process) { bytes, size -> answer.write(bytes, 0, size); answer.size() <= most }
                }
                if (answer.size() > most) throw ComputerError("The computer sent more than it was asked for.")
                val ended = ended(process)
                if (ended.exitCode != 0) throw ComputerError(ended.errors.ifEmpty { "The computer reported exit code ${ended.exitCode}." }.takeLast(600))
                answer.toByteArray()
            } ?: throw ComputerError("The transfer took longer than ${TRANSFER_MS / 60_000} minutes and was stopped.")
        } finally { process.close() }
    }

    private suspend fun open(computer: Computer, remote: String, merge: Boolean): LinuxProcess {
        SshTarget.problem(computer)?.let { throw ComputerError("“${computer.name}” is not set up correctly: $it") }
        if (computer.knownHosts.isBlank()) throw ComputerError("“${computer.name}” has not been confirmed yet. The user has to press Connect for it in Backstage's settings under Computers & devices.", hostKey = true)
        return LinuxProcess.open(host, containerId, SshRemote.client(computer, remote, merge))
    }

    /** Hands on the output until its end, or until [take] has enough. A connection that breaks off is an end as well. */
    private fun drain(process: LinuxProcess, take: (ByteArray, Int) -> Boolean) {
        val buffer = ByteArray(65_536)
        while (true) {
            val size = try { process.input.read(buffer) } catch (_: IOException) { return }
            if (size < 0 || !take(buffer, size)) return
        }
    }

    /** How the client ended. Throws when it was the client itself that failed, not the command on the computer. */
    private suspend fun ended(process: LinuxProcess): Ended {
        val end = process.exit()
        if (end.text == LinuxProcess.STOLEN) throw ComputerError(end.text)
        if (SshRemote.NO_CLIENT in end.text && end.exitCode == 97) throw missing()
        val own = end.text.substringAfterLast(SshRemote.CLIENT_ERROR, "").trim()
        if (end.exitCode == 255 && own.isNotEmpty()) throw SshRemote.failure(own)
        if (end.exitCode == -1) throw ComputerError("The connection reached the time limit of one hour.")
        return Ended(end.exitCode, end.text.trim())
    }

    private fun missing() = ComputerError("The SSH client is not installed in Linux.", sshMissing = true)

    private fun indexOf(data: ByteArray, part: ByteArray, from: Int = 0): Int =
        (from..data.size - part.size).firstOrNull { at -> part.indices.all { data[at + it] == part[it] } } ?: -1

    companion object {
        private const val TRANSFER_MS = 15 * 60_000L
        /** Room for what the start-up files of a shell may print. */
        private const val NOISE = 65_536

        const val INSTALL = "export DEBIAN_FRONTEND=noninteractive\n" +
            "if command -v apt-get >/dev/null; then apt-get update && apt-get install -y --no-install-recommends openssh-client\n" +
            "elif command -v pacman >/dev/null; then pacman -S --noconfirm --needed openssh || pacman -Sy --noconfirm --needed openssh\n" +
            "elif command -v dnf >/dev/null; then dnf install -y openssh-clients\n" +
            "elif command -v apk >/dev/null; then apk add openssh-client\n" +
            "elif command -v zypper >/dev/null; then zypper --non-interactive install openssh-clients\n" +
            "else echo 'No known package manager in this Linux. Install the OpenSSH client by hand.'; exit 1; fi || exit 1\n" +
            "command -v ssh >/dev/null && command -v ssh-keyscan >/dev/null"
    }
}

/** Keeps the start and the end of a long output: a fifth of [max] characters from its start, the rest from its end. */
internal class KeptOutput(private val max: Int) {
    private val head = java.io.ByteArrayOutputStream()
    private val tail = ByteArray(max - max / 5)
    private var tailSize = 0L

    val truncated: Boolean get() = tailSize > tail.size

    fun add(bytes: ByteArray, size: Int) = synchronized(this) {
        val first = minOf(size, max / 5 - head.size())
        head.write(bytes, 0, first)
        for (i in first until size) tail[(tailSize++ % tail.size).toInt()] = bytes[i]
    }

    fun text(): String = synchronized(this) {
        val start = head.toByteArray()
        if (!truncated) return String(start + tail.copyOf(tailSize.toInt())).trimEnd('\n')
        val at = (tailSize % tail.size).toInt()
        val end = tail.copyOfRange(at, tail.size) + tail.copyOf(at)
        String(start) + LinuxShell.CUT + String(end).trimEnd('\n')
    }
}
