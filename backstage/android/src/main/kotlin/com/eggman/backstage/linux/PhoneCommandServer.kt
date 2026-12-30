package com.eggman.backstage.linux

import com.eggman.backstage.mcp.HttpError
import com.eggman.backstage.mcp.HttpReader
import com.eggman.backstage.mcp.HttpRequest
import com.eggman.backstage.mcp.HttpResponse
import com.eggman.backstage.mcp.HttpWriter
import com.eggman.backstage.mcp.TokenAuth
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Answers the "phone" program of one Linux command: on the loopback address only, with a token of its own, until
 * [close] or the end of [parent]. Calls run one after another, in [ctx], the context of that command.
 */
class PhoneCommandServer(private val ctx: ToolContext, private val phone: PhoneTools, parent: CoroutineScope) {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + job)
    private val token = secret()
    private val ticket = secret()
    private val ticketUsed = AtomicBoolean()
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val connections = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private val oneCall = Mutex()
    private val images = LinkedHashMap<String, ByteArray>()
    @Volatile private var refused = false
    /** A call worked on a screen, so what the agent saw of it before may be out of date. */
    @Volatile var usedScreen = false; private set

    /**
     * What the command needs to reach this server. It ends up in process arguments, so it holds only a ticket, which
     * [SETUP] trades for the token before the command itself starts. A ticket that is used twice was read by another
     * program as well, and one of the two has the token now: the server ends.
     */
    val environment: Map<String, String> = mapOf("BACKSTAGE_PHONE_PORT" to socket.localPort.toString(), "BACKSTAGE_PHONE_TOKEN" to ticket)

    init {
        // Closing the sockets is what ends the blocking calls below when the task ends.
        scope.launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { closeSockets() } }
        scope.launch(Dispatchers.IO) {
            while (true) {
                val client = try { socket.accept() } catch (_: java.io.IOException) { break }
                if (connections.size >= MAX_CONNECTIONS) { runCatching { client.close() }; continue }
                connections += client
                launch { try { serve(client) } finally { connections -= client; runCatching { client.close() } } }
            }
        }
    }

    fun close() {
        job.cancel()
        closeSockets()
    }

    private fun closeSockets() {
        runCatching { socket.close() }
        connections.forEach { runCatching { it.close() } }
    }

    private suspend fun serve(client: Socket) = coroutineScope {
        client.tcpNoDelay = true
        val input = client.getInputStream().buffered()
        val output = client.getOutputStream()
        // The peer may be any app on the phone until its token is checked: it gets little time.
        val clock = launch { delay(READ_MS); runCatching { client.close() } }
        val response = try {
            val request = HttpReader(input, maxHeaders = 20, maxBody = MAX_BODY).read(::admit) ?: return@coroutineScope clock.cancel()
            clock.cancel()
            request.rejected ?: whileConnected(client, input) { answer(request) }
        } catch (e: HttpError) {
            text(e.status, e.message.orEmpty(), ok = false)
        } catch (_: java.io.IOException) {
            null
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            text(500, "The phone function failed: ${e.message ?: e.javaClass.simpleName}", ok = false)
        }
        clock.cancel()
        if (response != null) runCatching { HttpWriter.write(output, response, keepAlive = false) }
        runCatching { client.close() }
    }

    private fun admit(request: HttpRequest): HttpReader.Gate =
        if (TokenAuth.check(request.header("authorization"), if (request.path == "/token") ticket else token)) HttpReader.Gate() else HttpReader.Gate(reject = HttpResponse.text(401, "Not allowed\n"))

    /** Runs [block]; a caller that goes away (a script that was stopped) ends it. Null: nobody is left to answer. */
    private suspend fun whileConnected(client: Socket, input: java.io.InputStream, block: suspend () -> HttpResponse): HttpResponse? = coroutineScope {
        // Tools run where the Linux command's own coroutine runs, not on the thread that waits for the socket.
        val work = scope.async { block() }
        val watch = launch { runCatching { input.read() }; work.cancel() }
        try { work.await() } catch (c: CancellationException) {
            if (!job.isActive) throw c
            null
        } finally {
            work.cancel()
            // The watcher sits in a blocking read; only the end of the input wakes it.
            runCatching { client.shutdownInput() }
            watch.cancel()
        }
    }

    private suspend fun answer(request: HttpRequest): HttpResponse {
        val (kind, name) = request.path.removePrefix("/").let { it.substringBefore('/') to it.substringAfter('/', "") }
        return when {
            request.method == "GET" && request.path == "/token" ->
                if (ticketUsed.compareAndSet(false, true)) text(200, token) else { close(); text(404, "The ticket was used already", ok = false) }
            request.method == "GET" && kind == "tools" && name.isEmpty() -> text(200, list(phone.tools))
            request.method == "GET" && kind == "help" -> phone.tools.firstOrNull { it.name == name }?.let { text(200, help(it)) }
                ?: text(404, "There is no phone function “$name” in this task. phone list shows them.", ok = false)
            request.method == "GET" && kind == "image" -> synchronized(images) { images.remove(name) }?.let { HttpResponse(200, it, "application/octet-stream") }
                ?: text(404, "No such picture", ok = false)
            request.method == "POST" && kind == "call" -> oneCall.withLock { call(name, request) }
            else -> text(404, "Unknown request", ok = false)
        }
    }

    private suspend fun call(name: String, request: HttpRequest): HttpResponse {
        if (refused) return text(200, "Not done: the user refused an earlier call of this command. Stop here and report it.", ok = false)
        val args = try {
            val tool = phone.tools.firstOrNull { it.name == name }
            arguments(request.body, tool?.takeIf { request.header("x-backstage-arguments") == "text" })
        } catch (e: IllegalArgumentException) {
            return text(200, "Invalid arguments for $name: ${e.message}", ok = false)
        }
        val screens = phone.tools.firstOrNull { it.name == name }?.targets?.isNotEmpty() == true
        if (screens) usedScreen = true
        val result = phone.call(ctx, name, args)
        if (result.isError && result.text.startsWith(TaskPhoneTools.REFUSED)) refused = true
        return respond(result)
    }

    private fun respond(result: ToolResult): HttpResponse {
        val image = result.image?.let { picture ->
            val bytes = runCatching { Base64.getMimeDecoder().decode(picture.base64) }.getOrNull() ?: return@let null
            val id = LinuxShell.newId() + when (picture.mediaType) { "image/png" -> ".png"; "image/webp" -> ".webp"; "image/gif" -> ".gif"; else -> ".jpg" }
            synchronized(images) {
                images[id] = bytes
                while (images.size > MAX_IMAGES) images.remove(images.keys.first())
            }
            id
        }
        return text(200, result.text, ok = !result.isError, image = image)
    }

    companion object {
        /**
         * Goes in front of a command that may use the "phone" program. Only the program Backstage installed gets the ticket,
         * and it comes first in the PATH, so that no other "phone" gets the token either.
         */
        val SETUP: String by lazy {
            "backstage_bin=\"\$(readlink -f -- \"\$HOME\")/backstage/.bin\"\n" +
                "if [ \"\$(readlink -f -- \"\$backstage_bin/phone\")\" = \"\$backstage_bin/phone\" ] && [ \"\$(sha256sum < \"\$backstage_bin/phone\" | cut -d ' ' -f 1)\" = ${PhoneScript.digest} ]; then\n" +
                "export PATH=\"\$backstage_bin:\$PATH\"\nBACKSTAGE_PHONE_TOKEN=\$(\"\$backstage_bin/phone\" --token 2>/dev/null)\n" +
                "else unset BACKSTAGE_PHONE_PORT BACKSTAGE_PHONE_TOKEN; echo \"The phone command is off: \$backstage_bin/phone is not the program Backstage installed.\" >&2\nfi\nunset backstage_bin\n"
        }

        private fun secret() = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

        private const val MAX_CONNECTIONS = 16
        private const val MAX_IMAGES = 4
        const val MAX_BODY = 1_048_576
        private const val READ_MS = 20_000L

        private fun text(status: Int, text: String, ok: Boolean = true, image: String? = null) = HttpResponse.text(status, text.trimEnd('\n') + "\n",
            mapOf("X-Backstage-Result" to if (ok) "ok" else "error") + (image?.let { mapOf("X-Backstage-Image" to it) } ?: emptyMap()))

        internal fun list(tools: List<Tool>): String = tools.sortedBy { it.name }.joinToString("\n") { t ->
            t.name + "  " + t.description.substringBefore(". ").replace(Regex("\\s+"), " ").take(140)
        }

        internal fun help(tool: Tool): String = buildString {
            append(tool.name).append("\n").append(tool.description).append("\n")
            val schema = tool.spec().schema
            val properties = schema.optJSONObject("properties") ?: JSONObject()
            val required = schema.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            if (properties.length() == 0) append("\nNo arguments.")
            properties.keys().asSequence().sortedBy { it !in required }.forEach { key ->
                val p = properties.optJSONObject(key) ?: JSONObject()
                append("\n  ").append(key).append(" (").append(p.opt("type")?.toString() ?: "any").append(if (key in required) ", required)" else ")")
                p.optString("description").takeIf { it.isNotEmpty() }?.let { append(": ").append(it) }
                p.optJSONArray("enum")?.let { append(" One of: ").append((0 until it.length()).joinToString { i -> it.optString(i) }) }
            }
        }

        /**
         * The JSON object in [body]. With [textFor], every value is text from the command line and becomes what that
         * tool's schema asks for; a name the tool does not know is refused, as it is most likely a typing error.
         */
        internal fun arguments(body: ByteArray, textFor: Tool?): JSONObject {
            val source = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString() }
                catch (_: CharacterCodingException) { throw IllegalArgumentException("the text is not UTF-8") }
            val args = parse(source) as? JSONObject ?: throw IllegalArgumentException("not a JSON object")
            val properties = textFor?.spec()?.schema?.optJSONObject("properties") ?: return args
            args.keys().asSequence().toList().forEach { key ->
                val type = (properties.optJSONObject(key) ?: throw IllegalArgumentException("there is no argument “$key”. It takes: ${properties.keys().asSequence().joinToString().ifEmpty { "none" }}")).opt("type")
                val value = args.optString(key)
                args.put(key, when (type) {
                    "integer" -> value.trim().toLongOrNull() ?: throw IllegalArgumentException("$key must be a whole number")
                    "number" -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw IllegalArgumentException("$key must be a number")
                    "boolean" -> when (value.trim().lowercase()) {
                        "true", "yes", "1" -> true
                        "false", "no", "0" -> false
                        else -> throw IllegalArgumentException("$key must be true or false")
                    }
                    "array" -> parse(value) as? JSONArray ?: throw IllegalArgumentException("$key must be a JSON array")
                    "object" -> parse(value) as? JSONObject ?: throw IllegalArgumentException("$key must be a JSON object")
                    else -> value
                })
            }
            return args
        }

        private fun parse(text: String): Any? = try {
            val tokener = JSONTokener(text)
            tokener.nextValue().also { if (tokener.nextClean() != '\u0000') throw IllegalArgumentException("text after the JSON value") }
        } catch (_: JSONException) {
            throw IllegalArgumentException("not valid JSON")
        } catch (_: StackOverflowError) {
            throw IllegalArgumentException("the JSON is nested too deeply")
        }
    }
}
