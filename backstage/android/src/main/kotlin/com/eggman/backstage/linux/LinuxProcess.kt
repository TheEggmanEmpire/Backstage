package com.eggman.backstage.linux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

class LinuxProcessError(message: String) : IOException(message)

/**
 * A running program in a Linux container with its own input and output streams.
 *
 * [LinuxHost.run] only answers when a script has ended, so the script connects back to a loopback port of this app,
 * proves itself with a one-time token and gets its command through that connection, which then becomes the program's
 * stdin and stdout. The script itself travels in process arguments, so it holds the port and the token but never the
 * command or its environment, which may contain secrets. Other apps cannot see these arguments, but programs in the same
 * Linux can, as they can read the private files of the program itself. A token that is used a second time was read by such
 * a program: everything ends then. Error output goes to a bounded file.
 */
class LinuxProcess private constructor(
    private val host: LinuxHost,
    private val containerId: String,
    private val id: String,
    private val socket: Socket,
    private val ended: Deferred<LinuxHost.Output>,
) {
    /** What the program writes to its stdout. Blocking: read it inside [blocking]. */
    val input: InputStream = socket.getInputStream()
    /** The program's stdin. Blocking: write it inside [blocking]. */
    val output: OutputStream = socket.getOutputStream()
    @Volatile private var closed = false

    /** False after [close], and once the program or the time limit of [LinuxHost.run] ended it. */
    val running: Boolean get() = !closed && ended.isActive

    /** The program reads the end of its stdin; its output stays open. */
    fun finishInput() { runCatching { socket.shutdownOutput() } }

    /** Runs blocking stream work. Cancelling the caller closes the streams, so the work ends at once. */
    suspend fun <T> blocking(work: () -> T): T = coroutineScope {
        val job = async(Dispatchers.IO) { runCatching(work) }
        try { job.await().getOrThrow() } catch (t: Throwable) {
            if (!job.isCompleted) runCatching { socket.close() }
            throw t
        }
    }

    /** Waits for the program's end: its exit code (-1: the time limit) and the end of its error output. */
    suspend fun exit(): LinuxHost.Output = ended.await()

    /** The end of what the program wrote to stderr so far. */
    suspend fun errorText(): String {
        val end = withTimeoutOrNull(2_000) { ended.await() }
        val text = end?.text ?: runCatching { host.run(containerId, errors(id), 20).text }.getOrDefault("")
        return text.trim()
    }

    /** Ends the program and everything it started. */
    suspend fun close() {
        closed = true
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) { runCatching { socket.close() } }
            if (ended.isActive) stop(host, containerId, id, started = true)
        }
    }

    companion object {
        private const val ACCEPT_MS = 15_000L
        private const val MAX_WAITING = 16
        /** The text of [exit] when the program was ended because of a second connection. */
        internal const val STOLEN = "Another program in Linux used the connection meant for this program, so it was ended. " +
            "That program may have seen the command and its secrets. Check what runs in Linux."
        const val MAX_COMMAND = 200_000
        private val random = SecureRandom()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * Starts [command] with bash in [directory] (null: the home directory). The command may keep private files in the
         * folder `"$backstage_dir"`, which it creates itself and which is removed when the program ends, however it ends.
         */
        suspend fun open(
            host: LinuxHost,
            containerId: String,
            command: String,
            environment: Map<String, String> = emptyMap(),
            directory: String? = null,
        ): LinuxProcess {
            require(environment.keys.all { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) }) { "Invalid environment variable name" }
            val id = LinuxShell.newId()
            val setup = buildString {
                append("umask 022\nbackstage_dir=${LinuxShell.RUN}/$id.d\n")
                environment.forEach { (key, value) -> append("export $key=").append(LinuxShell.quote(value)).append('\n') }
                append(if (directory == null) "cd\n" else "cd -- ${LinuxShell.quote(directory)} || exit 1\n")
                append(command).append('\n')
            }
            require('\u0000' !in setup) { "The command must not contain NUL" }
            require(setup.length <= MAX_COMMAND) { "The command is longer than $MAX_COMMAND characters" }

            val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val server = withContext(Dispatchers.IO) { ServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) }
            val found = CompletableDeferred<Socket>()
            val stolen = java.util.concurrent.atomic.AtomicBoolean()
            val ended = scope.async {
                val result = runCatching { host.run(containerId, script(id, server.localPort, token), LinuxShell.MAX_SECONDS) }
                    .getOrElse { LinuxHost.Output(126, it.message ?: it.javaClass.simpleName) }
                // Out of time: only the waiting script is known to be gone.
                if (result.exitCode == -1) stop(host, containerId, id, started = true)
                if (stolen.get()) LinuxHost.Output(126, STOLEN) else result
            }
            // Listens until the script must have connected, also when the token was used already.
            scope.launch { delay(ACCEPT_MS); runCatching { server.close() } }
            ended.invokeOnCompletion { runCatching { server.close() } }
            var opened = false
            try {
                scope.launch {
                    accept(server, token, found) {
                        stolen.set(true)
                        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                        runCatching { found.getCompleted().close() }
                        stop(host, containerId, id, started = true)
                    }
                }
                val socket = withTimeoutOrNull(ACCEPT_MS) {
                    select<Socket> {
                        found.onAwait { it }
                        ended.onAwait { throw LinuxProcessError("The program could not start: ${it.text.trim().takeLast(1_000).ifEmpty { "exit code ${it.exitCode}" }}") }
                    }
                } ?: throw LinuxProcessError("Linux did not start the program within ${ACCEPT_MS / 1_000} seconds.")
                val process = LinuxProcess(host, containerId, id, socket, ended)
                process.blocking {
                    socket.tcpNoDelay = true
                    process.output.write(setup.toByteArray())
                    process.output.write(0)
                    process.output.flush()
                }
                opened = true
                return process
            } finally {
                withContext(NonCancellable) {
                    if (!opened) {
                        withContext(Dispatchers.IO) { runCatching { server.close() } }
                        found.cancel()
                        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                        runCatching { found.getCompleted().close() }
                        if (ended.isActive) stop(host, containerId, id, started = false)
                    }
                }
            }
        }

        /**
         * Hands the first connection that knows [token] to [found]; a second one is reported to [again]. Connections without
         * the token are closed and change nothing.
         */
        private fun accept(server: ServerSocket, token: String, found: CompletableDeferred<Socket>, again: suspend () -> Unit) {
            val expected = "$token\n".toByteArray()
            val waiting = AtomicInteger()
            while (!found.isCancelled) {
                val socket = try { server.accept() } catch (_: IOException) { return }
                if (waiting.incrementAndGet() > MAX_WAITING) {
                    waiting.decrementAndGet()
                    runCatching { socket.close() }
                    continue
                }
                scope.launch {
                    val valid = runCatching { proves(socket, expected) }.getOrDefault(false)
                    waiting.decrementAndGet()
                    if (valid && found.complete(socket)) return@launch
                    runCatching { socket.close() }
                    if (valid && !found.isCancelled) again()
                }
            }
        }

        private fun proves(socket: Socket, expected: ByteArray): Boolean {
            val end = System.nanoTime() + 5_000_000_000L
            val got = ByteArray(expected.size)
            var size = 0
            while (size < got.size) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) return false
                socket.soTimeout = left.toInt().coerceAtLeast(1)
                val read = socket.getInputStream().read(got, size, got.size - size)
                if (read < 0) return false
                size += read
            }
            socket.soTimeout = 0
            return MessageDigest.isEqual(got, expected)
        }

        private suspend fun stop(host: LinuxHost, containerId: String, id: String, started: Boolean) {
            val run = "${LinuxShell.RUN}/$id"
            // Without a pid file a connected program has ended. One that has not connected yet finds the .stop file, or
            // nobody who listens, and ends by itself.
            val job = scope.launch {
                runCatching {
                    host.run(containerId, "touch $run.stop\np=\$(cat $run.pid 2>/dev/null)\nif [ -n \"\$p\" ]; then\n" +
                        "kill -TERM -\$p 2>/dev/null\n" +
                        "n=0; while kill -0 -\$p 2>/dev/null && [ \$n -lt 20 ]; do sleep 0.1; n=\$((n+1)); done\n" +
                        "kill -KILL -\$p 2>/dev/null\nrm -rf $run.*\n" + (if (started) "else rm -rf $run.*\n" else "") + "fi", 20)
                }
            }
            withTimeoutOrNull(4_000) { job.join() }
        }

        private fun errors(id: String) = "cat ${LinuxShell.RUN}/$id.old ${LinuxShell.RUN}/$id.err 2>/dev/null | tail -c 4000"

        /** The script for the container's /bin/sh: it runs [connect] in a process group of its own and cleans up after it. */
        internal fun script(id: String, port: Int, token: String): String {
            val dir = LinuxShell.RUN
            val run = "$dir/$id"
            return "umask 077; mkdir -p $dir && chmod 700 $dir || exit 126\n" +
                "command -v bash >/dev/null && command -v setsid >/dev/null || { echo 'This Linux needs bash and setsid (util-linux)'; exit 126; }\n" +
                // Private folders of runs that a restart of the phone cut off. No run lasts longer than an hour.
                "find $dir -maxdepth 1 \\( -name '*.d' -o -name '*.stop' \\) -mmin +90 -exec rm -rf {} + 2>/dev/null\n" +
                "[ ! -e $run.stop ] || { rm -rf $run.*; exit 143; }\n" +
                "setsid bash -c ${LinuxShell.quote(connect(run, port, token))} backstage </dev/null >/dev/null 2>&1 &\n" +
                "p=\$!\n" +
                "[ ! -e $run.stop ] || kill -KILL -\$p 2>/dev/null || kill -KILL \$p 2>/dev/null\n" +
                "wait \$p; rc=\$?\n" +
                "n=0; while kill -0 -\$p 2>/dev/null && [ \$n -lt 10 ]; do sleep 0.1; n=\$((n+1)); done; kill -KILL -\$p 2>/dev/null\n" +
                "${errors(id)}\nrm -rf $run.*; exit \$rc"
        }

        /** Error output is kept in two files of at most 1 MB: the older one is dropped when the newer one is full. */
        private fun connect(run: String, port: Int, token: String): String =
            // Written before the connection: whoever has the connection can end the program.
            "echo \$\$ > $run.pid\n" +
                "keep() { while :; do dd bs=4096 count=256 of=$run.err 2>/dev/null; [ -s $run.err ] || break; mv -f $run.err $run.old; done; }\n" +
                "exec 2> >(keep)\n" +
                "exec 3<>/dev/tcp/127.0.0.1/$port || { echo 'Linux could not connect to the app' >&2; exit 125; }\n" +
                "printf '%s\\n' $token >&3\n" +
                "IFS= read -r -d '' setup <&3 || exit 125\n" +
                "exec <&3 >&3 3>&-\n" +
                "eval \"\$setup\""
    }
}
