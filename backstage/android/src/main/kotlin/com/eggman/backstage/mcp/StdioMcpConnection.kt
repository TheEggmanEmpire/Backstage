package com.eggman.backstage.mcp

import com.eggman.backstage.linux.LinuxProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * JSON-RPC with one running MCP server program: one message per line on its stdin and stdout. Lines that are no JSON-RPC
 * message (log output) are skipped. [clean] removes secrets from error texts.
 */
internal class StdioMcpConnection(
    private val process: LinuxProcess,
    private val scope: CoroutineScope,
    private val maxMessage: Int = MAX_MESSAGE,
    private val clean: (String) -> String = { it },
) {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val outgoing = Channel<String>(64)
    /** Why the connection is over, or null while it works. */
    @Volatile var ended: String? = null
        private set
    val alive: Boolean get() = ended == null && process.running
    val idle: Boolean get() = pending.isEmpty()

    init {
        scope.launch { read() }
        scope.launch {
            try {
                for (line in outgoing) process.blocking { process.output.write(line.toByteArray()); process.output.write('\n'.code); process.output.flush() }
            } catch (_: IOException) {
                // The reader sees the end of the program as well and reports it.
            }
        }
    }

    suspend fun notify(message: JSONObject) = send(message)

    private suspend fun send(message: JSONObject) {
        try { outgoing.send(message.toString()) } catch (_: ClosedSendChannelException) { throw McpRemoteException(ended ?: "The MCP server program ended.") }
    }

    /** Sends the request [message] and waits for its answer, at most [timeoutMs]. */
    suspend fun request(message: JSONObject, id: Int, timeoutMs: Long): JSONObject {
        val call = message.optString("method") == "tools/call"
        val answer = CompletableDeferred<JSONObject>()
        pending[id.toString()] = answer
        try {
            ended?.let { throw McpRemoteException(it) }
            withTimeoutOrNull(timeoutMs) { send(message); answer.await() }?.let { return it }
            cancelled(id)
            val seconds = timeoutMs / 1_000
            throw McpRemoteException(if (call) "The MCP tool call timed out after $seconds s and may have completed. Check its outcome before retrying."
                else "The MCP server did not answer within $seconds s. ${details()}".trim())
        } catch (c: CancellationException) {
            cancelled(id)
            throw c
        } catch (e: McpRemoteException) {
            if (call && ended != null) throw McpRemoteException("The MCP server ended during the call, which may have taken effect. ${e.message}")
            throw e
        } finally {
            pending.remove(id.toString())
        }
    }

    private fun cancelled(id: Int) {
        outgoing.trySend(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/cancelled")
            .put("params", JSONObject().put("requestId", id)).toString())
    }

    private suspend fun details(): String = clean(process.errorText()).takeLast(1_500).let { if (it.isEmpty()) "" else "Its last output:\n$it" }

    suspend fun close(reason: String) {
        end(reason)
        process.close()
    }

    private fun end(reason: String) {
        synchronized(this) { if (ended == null) ended = reason }
        outgoing.close()
        pending.values.forEach { it.completeExceptionally(McpRemoteException(ended ?: reason)) }
    }

    private suspend fun read() {
        val problem = try {
            process.blocking { readLines() }
            null
        } catch (_: IOException) { null } catch (e: McpRemoteException) { e.message }
        if (ended == null) end(problem ?: "The MCP server program ended. ${details()}".trim())
        process.close()
    }

    private fun readLines() {
        val stream = BufferedInputStream(process.input, 65_536)
        val line = ByteArrayOutputStream()
        while (true) {
            val next = stream.read()
            if (next == -1) return
            if (next != '\n'.code) {
                if (line.size() >= maxMessage) throw McpRemoteException("The MCP server sent a message larger than ${maxMessage / 1_048_576} MB.")
                line.write(next)
                continue
            }
            val text = line.toString("UTF-8").trim()
            line.reset()
            if (text.startsWith("{") || text.startsWith("[")) receive(text)
        }
    }

    private fun receive(text: String) {
        when (val value = runCatching { JSONTokener(text).nextValue() }.getOrNull()) {
            is JSONObject -> message(value)
            is JSONArray -> for (i in 0 until value.length()) value.optJSONObject(i)?.let(::message)
        }
    }

    private fun message(json: JSONObject) {
        val id = json.opt("id")?.takeIf { it != JSONObject.NULL }
        if (json.has("method")) {
            // Without an id it is a notification: nothing to answer.
            if (id == null) return
            val answer = JSONObject().put("jsonrpc", "2.0").put("id", id)
            if (json.optString("method") == "ping") answer.put("result", JSONObject())
            else answer.put("error", JSONObject().put("code", -32601).put("message", "Method not found"))
            outgoing.trySend(answer.toString())
        } else if (id != null && (json.has("result") || json.has("error"))) {
            pending[id.toString()]?.complete(json)
        }
    }

    companion object {
        const val MAX_MESSAGE = 10 * 1_048_576
    }
}
