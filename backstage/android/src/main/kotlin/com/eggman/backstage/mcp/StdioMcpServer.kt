package com.eggman.backstage.mcp

import com.eggman.backstage.data.LocalMcpServer
import com.eggman.backstage.linux.LinuxProcess
import com.eggman.backstage.linux.LinuxShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Time limits of the MCP servers in Linux. */
internal class StdioMcpLimits(
    /** For starting a server, which may install its packages first. */
    val connectMs: Long = 180_000,
    val listMs: Long = 60_000,
    val callMs: Long = 120_000,
    val idleMs: Long = 10 * 60_000L,
    /** A program is replaced before the hour limit of a Linux command would end it in the middle of a call. */
    val maxAgeMs: Long = 50 * 60_000L,
    /** The pause after [failures] starts in a row that led to nothing. */
    val pauseMs: (failures: Int) -> Long = { failures -> minOf(5 * 60_000L, 2_000L shl (failures - 1).coerceIn(0, 10)) },
)

/**
 * One configured MCP server in Linux. Its program starts with the first request, is reused, starts again after it ended and
 * is stopped when nothing used it for a while. [McpClient] sees one lasting transport and repeats the handshake whenever
 * the program is a new one. [McpClient] sends one request at a time.
 */
internal class StdioMcpServer(
    val config: LocalMcpServer,
    /** The container chosen in Settings when this server was set up; empty: whichever [LinuxShell.open] finds. */
    val container: String,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val limits: StdioMcpLimits,
    /** Makes room for one more program and sets [reserved], then starts this one. */
    private val launch: suspend (StdioMcpServer) -> LinuxProcess,
) : McpTransport {
    val client = McpClient(this)
    @Volatile var tools: List<McpTool>? = null
    @Volatile var listedAt = Long.MIN_VALUE

    @Volatile private var connection: StdioMcpConnection? = null
    @Volatile private var version: String? = null
    @Volatile private var startedAt = 0L
    @Volatile var lastUse = 0L
        private set
    @Volatile private var stopped = false
    @Volatile private var failures = 0
    @Volatile private var retryAt = 0L
    @Volatile private var lastError = ""

    /** The place of a program that is about to start; [start] gives it back once the program itself counts, or failed. */
    @Volatile var reserved = false
    /** The program runs or is about to. */
    val occupied: Boolean get() = reserved || running
    val running: Boolean get() = connection?.alive == true
    val idle: Boolean get() = connection?.idle != false

    override var protocolVersion: String?
        get() = if (usable() != null) version else null
        set(value) { version = value }

    private fun usable(): StdioMcpConnection? =
        connection?.takeIf { it.alive && !(it.idle && clock() - startedAt >= limits.maxAgeMs) }

    fun sameProgram(other: LocalMcpServer, container: String) =
        other.command == config.command && other.environment == config.environment && container == this.container

    /** The next request may start the program at once, whatever happened before. */
    fun forgetFailures() { failures = 0; retryAt = 0 }

    override suspend fun exchange(message: JSONObject, id: Int?): JSONObject? {
        if (stopped) throw McpRemoteException(OFF)
        val method = message.optString("method")
        lastUse = clock()
        try {
            if (method == "initialize" && id != null) return start(message, id)
            val current = usable() ?: throw McpRemoteException(connection?.ended ?: "The MCP server program ended. Try again.")
            if (id == null) { current.notify(message); return null }
            return current.request(message, id, if (method == "tools/call") limits.callMs else limits.listMs).also { failures = 0 }
        } finally { lastUse = clock() }
    }

    private suspend fun start(message: JSONObject, id: Int): JSONObject {
        val wait = retryAt - clock()
        if (failures > 0 && wait > 0) throw McpRemoteException("The MCP server did not work and starts again in ${wait / 1_000 + 1} s at the earliest. $lastError".trim())
        connection?.close("The MCP server is starting again.")
        version = null
        failures++
        retryAt = clock() + limits.pauseMs(failures)
        val begin = clock()
        var process: LinuxProcess? = null
        try {
            withTimeoutOrNull(limits.connectMs) { process = launch(this@StdioMcpServer) }
            val next = StdioMcpConnection(process ?: throw McpRemoteException("Linux did not start the MCP server in time."), scope, clean = ::clean)
            connection = next
            startedAt = clock()
            if (stopped) throw McpRemoteException(OFF)
            val answer = next.request(message, id, (limits.connectMs - (clock() - begin)).coerceAtLeast(1_000))
            watch(next)
            return answer
        } catch (t: Throwable) {
            // Also when the caller was cancelled: a half-done handshake is of no use to the next one.
            connection?.close("The MCP server did not start.")
            process?.takeIf { it.running }?.close()
            retryAt = clock() + limits.pauseMs(failures)
            if (t is java.io.IOException || t is IllegalStateException && t !is kotlinx.coroutines.CancellationException) {
                lastError = clean(t.message.orEmpty())
                throw McpRemoteException(lastError)
            }
            if (t is McpRemoteException) lastError = t.message.orEmpty()
            throw t
        } finally { reserved = false }
    }

    private fun watch(current: StdioMcpConnection) = scope.launch {
        while (current.alive) {
            delay((limits.idleMs / 4).coerceIn(20, 60_000))
            if (current.idle && clock() - lastUse >= limits.idleMs) current.close("The MCP server was stopped because nothing used it.")
        }
    }

    /** Ends the program; the next request starts it again. */
    suspend fun pause() { connection?.close("The MCP server was stopped to make room for another one.") }

    /** Ends the program for good. */
    suspend fun stop() {
        stopped = true
        connection?.close(OFF)
    }

    private fun clean(text: String): String =
        config.environment.values.filter { it.length >= 4 }.sortedByDescending { it.length }.fold(text) { t, secret -> t.replace(secret, "•••") }

    private companion object {
        const val OFF = "This MCP server was switched off or changed in Settings."
    }
}
