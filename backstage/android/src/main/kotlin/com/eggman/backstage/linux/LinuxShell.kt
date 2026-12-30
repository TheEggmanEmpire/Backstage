package com.eggman.backstage.linux

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.Base64

class LinuxUnavailable(message: String) : IllegalStateException(message)

/**
 * Commands and files in one Linux container, for the agent's Linux tools. Every command runs in its own session (process
 * group), so cancelling the caller ends the whole command. Its output goes to files of a limited size that keep the start
 * and the end, so a command may print any amount and one that ran out of time still shows what it printed.
 */
class LinuxShell(private val host: LinuxHost, val containerId: String) {
    data class Result(val exitCode: Int, val output: String, val timedOut: Boolean, val truncated: Boolean) {
        val ok: Boolean get() = exitCode == 0
    }

    /**
     * Runs [command] with bash in [directory] (null: the home directory). [environment] is part of the script, which the
     * container's shell gets as a process argument: programs of the same user can read it, so it is no place for a
     * lasting secret ([runPrivately]). [maxOutput] characters of the output are kept, mostly from its end.
     *
     * With an [id] of its own (from [newId]) the caller can read the [output] while the command runs. When the command is
     * cancelled, that output stays until the caller calls [forget].
     */
    suspend fun run(
        command: String,
        directory: String? = null,
        environment: Map<String, String> = emptyMap(),
        timeoutSeconds: Int = 900,
        maxOutput: Int = 30_000,
        id: String? = null,
    ): Result {
        require('\u0000' !in command) { "The command must not contain NUL" }
        require(command.length <= MAX_COMMAND) { "The command is longer than $MAX_COMMAND characters: write a script file and run it" }
        val seconds = timeoutSeconds.coerceIn(1, MAX_SECONDS)
        val run = id ?: newId()
        var finished = false
        try {
            val output = host.run(containerId, wrap(run, command, directory, environment, maxOutput.coerceIn(1_000, 60_000), keepOutput = id != null), seconds)
            if (output.exitCode != -1) {
                finished = true
                val cut = output.text.contains(CUT)
                return Result(output.exitCode, output.text.trimEnd('\n'), timedOut = false, truncated = cut)
            }
            val rest = runCatching { output(run, maxOutput) }.getOrDefault("")
            return Result(-1, rest, timedOut = true, truncated = rest.contains(CUT))
        } finally {
            if (!finished) withContext(NonCancellable) { kill(run, keepOutput = id != null) }
        }
    }

    /** What the command started with [id] printed so far, or nothing when its files are gone. */
    suspend fun output(id: String, maxOutput: Int): String = host.run(containerId, tail(id, maxOutput.coerceIn(1_000, 60_000)), 30).text.trimEnd('\n')

    /** Removes the output a cancelled command left under [id]. */
    suspend fun forget(id: String) { host.run(containerId, "rm -f ${files(id, OUTPUT)}", 20) }

    /**
     * Runs a [command] that contains a secret. It reaches Linux through the connection of [LinuxProcess], so nothing of it
     * is in process arguments. Its input is empty.
     */
    suspend fun runPrivately(command: String, timeoutSeconds: Int, maxOutput: Int = 30_000): Result {
        val kept = KeptOutput(maxOutput)
        val process = LinuxProcess.open(host, containerId, "exec 2>&1\n$command")
        try {
            process.finishInput()
            val exitCode = withTimeoutOrNull(timeoutSeconds.coerceIn(1, MAX_SECONDS) * 1_000L) {
                process.blocking {
                    val buffer = ByteArray(16_384)
                    while (true) {
                        val size = try { process.input.read(buffer) } catch (_: java.io.IOException) { -1 }
                        if (size < 0) break
                        kept.add(buffer, size)
                    }
                }
                process.exit().also { if (it.text == LinuxProcess.STOLEN) throw LinuxProcessError(it.text) }.exitCode
            }
            return Result(exitCode ?: -1, kept.text(), timedOut = exitCode == null, truncated = kept.truncated)
        } finally { process.close() }
    }

    /** At most [limit] bytes of [path] from [offset]; [File.size] is the whole file's. Throws [LinuxFileError]. */
    suspend fun read(path: String, offset: Long = 0, limit: Int = MAX_FILE): File {
        require(offset >= 0 && limit in 1..MAX_FILE)
        val bytes = java.io.ByteArrayOutputStream()
        var size = -1L
        while (bytes.size() < limit) {
            val want = minOf(READ_CHUNK, limit - bytes.size())
            val at = offset + bytes.size()
            val out = host.run(containerId, "f=${quote(path)}\n[ -e \"\$f\" ] || { echo 'No such file'; exit 44; }\n" +
                "[ -f \"\$f\" ] || { echo 'Not a regular file'; exit 44; }\n[ -r \"\$f\" ] || { echo 'Permission denied'; exit 44; }\n" +
                "wc -c < \"\$f\" && tail -c +${at + 1} -- \"\$f\" | head -c $want | base64 -w 0", 60)
            if (out.exitCode != 0) throw LinuxFileError("$path: ${out.text.trim().ifEmpty { "cannot be read" }.take(300)}")
            size = out.text.substringBefore('\n').trim().toLongOrNull() ?: throw LinuxFileError("$path: unexpected answer from Linux")
            val part = runCatching { Base64.getDecoder().decode(out.text.substringAfter('\n', "").trim()) }
                .getOrElse { throw LinuxFileError("$path: unexpected answer from Linux") }
            bytes.write(part)
            if (part.size < want) break
        }
        return File(bytes.toByteArray(), size)
    }

    /**
     * Replaces [path] with [content], creating its folders. The file is changed in place: it keeps its owner and
     * permissions, a symbolic link keeps pointing to it, and it works on Android's shared storage as well. The new content
     * has arrived completely before that, and a copy of the old one is put back when the replacement fails. The content
     * travels in process arguments, so other programs in the same Linux can see it, as they can see the file.
     */
    suspend fun write(path: String, content: ByteArray) {
        require(content.size <= MAX_FILE) { "The file is larger than ${MAX_FILE / 1_048_576} MB" }
        val id = newId()
        val part = "$RUN/$id.new"
        val saved = "$RUN/$id.saved"
        try {
            var at = 0
            do {
                val end = minOf(at + WRITE_CHUNK, content.size)
                val data = Base64.getEncoder().encodeToString(content.copyOfRange(at, end))
                checked(path, "mkdir -p $RUN && chmod 700 $RUN && printf %s '$data' | base64 -d ${if (at == 0) ">" else ">>"} $part")
                at = end
            } while (at < content.size)
            val out = host.run(containerId, replace(path, part, saved), 600)
            if (out.exitCode == -1) throw LinuxFileError("$path: Linux did not finish in time. If the file is incomplete, its old content is in $saved")
            if (out.exitCode != 0) throw LinuxFileError("$path: ${out.text.trim().ifEmpty { "cannot be written" }.take(500)}")
        } finally {
            withContext(NonCancellable) { runCatching { host.run(containerId, "rm -f $part", 20) } }
        }
    }

    private suspend fun checked(path: String, script: String) {
        val out = host.run(containerId, script, 120)
        if (out.exitCode != 0) throw LinuxFileError("$path: ${out.text.trim().ifEmpty { "cannot be written" }.take(300)}")
    }

    private fun replace(path: String, part: String, saved: String) = """
f=${quote(path)}
[ ! -d "${'$'}f" ] || { echo 'Is a directory'; exit 1; }
f=${'$'}(readlink -f -- "${'$'}f" || printf %s "${'$'}f")
mkdir -p -- "${'$'}(dirname -- "${'$'}f")" || exit 1
if [ ! -e "${'$'}f" ]; then
  cp $part "${'$'}f" && { chmod 644 "${'$'}f" 2>/dev/null || :; } && cmp -s $part "${'$'}f" && exit 0
  rm -f -- "${'$'}f"
  echo 'The file could not be written completely'; exit 1
fi
[ -f "${'$'}f" ] || { echo 'Not a regular file'; exit 1; }
umask 077
cp -- "${'$'}f" $saved || { rm -f $saved; echo 'The file was not changed: there is no copy of its old content'; exit 1; }
if cat $part > "${'$'}f" && cmp -s $part "${'$'}f"; then rm -f $saved; exit 0; fi
if cmp -s $saved "${'$'}f" || { cat $saved > "${'$'}f" && cmp -s $saved "${'$'}f"; }; then
  rm -f $saved; echo 'The file could not be replaced and has its old content'
else
  echo 'The file could not be replaced and is damaged. Its old content is in $saved'
fi
exit 1""".trimStart()

    private suspend fun kill(id: String, keepOutput: Boolean) {
        // The caller may already be cancelled and must not wait long; the command ends in the background if Linux is slow.
        val job = cleanup.launch {
            runCatching {
                host.run(containerId, "touch $RUN/$id.stop\np=\$(cat $RUN/$id.pid 2>/dev/null) && [ -n \"\$p\" ] && {\n" +
                    "kill -TERM -\$p 2>/dev/null; n=0; while kill -0 -\$p 2>/dev/null && [ \$n -lt 20 ]; do sleep 0.1; n=\$((n+1)); done; kill -KILL -\$p 2>/dev/null; }\n" +
                    "rm -f ${files(id, listOf("sh", "pid", "keep") + if (keepOutput) emptyList() else OUTPUT)}", 20)
            }
        }
        withTimeoutOrNull(3_000) { job.join() }
    }

    class File(val bytes: ByteArray, val size: Long)

    companion object {
        const val MAX_SECONDS = 3_600
        const val MAX_COMMAND = 60_000
        const val MAX_FILE = 10 * 1_048_576
        /** Working files of running commands inside the container. */
        const val RUN = "/tmp/.backstage-run"
        const val CUT = "\n[... output cut here ...]\n"
        /** The endings of the files with a command's output ([keeper]). */
        private val OUTPUT = listOf("out", "old", "head", "end")
        private const val HEAD = 65_536
        private fun files(id: String, endings: List<String>) = endings.joinToString(" ") { "$RUN/$id.$it" }
        private const val READ_CHUNK = 45_000
        private const val WRITE_CHUNK = 72_000
        private val random = SecureRandom()
        private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun newId(): String = ByteArray(10).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        private fun wrap(id: String, command: String, directory: String?, environment: Map<String, String>, maxOutput: Int, keepOutput: Boolean): String = buildString {
            require(environment.keys.all { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) }) { "Invalid environment variable name" }
            append("umask 077; mkdir -p $RUN && chmod 700 $RUN || exit 126\n")
            append("printf %s ").append(quote(buildString {
                append("umask 022\n")
                environment.forEach { (key, value) -> append("export $key=").append(quote(value)).append('\n') }
                append(if (directory == null) "cd\n" else "cd -- ${quote(directory)} || exit 1\n")
                append(command).append('\n')
            })).append(" > $RUN/$id.sh\n")
            append("printf %s ").append(quote(keeper(id))).append(" > $RUN/$id.keep && : > $RUN/$id.out || exit 126\n")
            append("[ ! -e $RUN/$id.stop ] || { rm -f $RUN/$id.*; exit 143; }\n")
            // The keeper has a session of its own: it must outlive a command that ends its whole process group.
            append("setsid bash -c 'exec > >(exec setsid bash $RUN/$id.keep >/dev/null 2>&1) 2>&1 < /dev/null; exec bash $RUN/$id.sh' &\np=\$!; echo \$p > $RUN/$id.pid\n")
            append("[ ! -e $RUN/$id.stop ] || kill -KILL -\$p 2>/dev/null\n")
            append("wait \$p; rc=\$?\n")
            // What the command left running in the background may hold the output open: that is not waited for.
            append("n=0; while [ ! -e $RUN/$id.end ] && [ \$n -lt 40 ]; do sleep 0.05; n=\$((n+1)); done\n")
            append(tail(id, maxOutput)).append('\n')
            // A cancelled command may get here as well, when nobody has read this answer.
            if (keepOutput) append("[ ! -e $RUN/$id.stop ] || { rm -f ${files(id, listOf("sh", "pid", "keep", "stop"))}; exit \$rc; }\n")
            append("rm -f $RUN/$id.*; exit \$rc")
        }

        /**
         * Stores a command's output from its stdin: all of it up to about 1 MB, of more only the start and at least the last
         * 1 MB. Once the command's script is gone nobody reads the output, and it is only taken off the pipe, so that a
         * program that still runs is not ended by it. cat does the appending: the dd of uutils coreutils empties the file
         * when the pipe is at its end, and with notrunc it holds the output back until then.
         */
        private fun keeper(id: String): String = """
o=$RUN/$id
while [ -e ${'$'}o.sh ]; do
  a=${'$'}(wc -c < ${'$'}o.out)
  dd bs=65536 count=16 | cat >> ${'$'}o.out
  b=${'$'}(wc -c < ${'$'}o.out)
  [ "${'$'}b" -gt "${'$'}a" ] || break
  if [ "${'$'}b" -gt 1048576 ]; then
    [ -e ${'$'}o.head ] || head -c $HEAD ${'$'}o.out > ${'$'}o.head
    mv -f ${'$'}o.out ${'$'}o.old
    : > ${'$'}o.out
  fi
done
[ ! -e ${'$'}o.sh ] || : > ${'$'}o.end
exec cat > /dev/null
""".trimStart()

        /** Prints the kept part of a command's output: its first fifth and its end, or everything when it is short. */
        private fun tail(id: String, maxOutput: Int): String {
            val head = maxOutput / 5
            val cut = "printf ${quote(CUT.replace("\n", "\\n"))}"
            return "o=$RUN/$id\nif [ -e \$o.head ]; then head -c $head \$o.head; $cut; cat \$o.old \$o.out 2>/dev/null | tail -c ${maxOutput - head}\n" +
                "elif [ -e \$o.out ]; then s=\$(wc -c < \$o.out)\n" +
                "if [ \"\$s\" -le $maxOutput ]; then cat \$o.out 2>/dev/null; else head -c $head \$o.out; $cut; tail -c ${maxOutput - head} \$o.out; fi; fi"
        }

        /** The container the agent works in: the chosen one, else a running one, else the first installed one. */
        suspend fun open(host: LinuxHost?, chosen: String): LinuxShell {
            val h = host ?: throw LinuxUnavailable("Linux is not part of this build.")
            val installed = try { h.containers().filter { it.installed } }
                catch (c: CancellationException) { throw c }
                catch (e: Exception) { throw LinuxUnavailable("Linux is not available: ${e.message ?: e.javaClass.simpleName}") }
            val container = installed.firstOrNull { it.id == chosen } ?: installed.firstOrNull { it.running } ?: installed.firstOrNull()
                ?: throw LinuxUnavailable("No Linux is installed yet. The user can install one on Backstage's Linux page.")
            return LinuxShell(h, container.id)
        }
    }
}

class LinuxFileError(message: String) : java.io.IOException(message)
