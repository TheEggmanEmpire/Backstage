package com.eggman.backstage.mcp

import com.eggman.backstage.data.LocalMcpServer
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.linux.LinuxProcess
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.LinuxUnavailable
import com.eggman.backstage.tools.Tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The tools of the MCP servers that run as programs in the Linux container. A task never waits for a server: it gets the
 * tool list known so far, which is refreshed in the background, and a server program starts when one of its tools is used.
 * The lists are kept in [store], so they are there right after the app starts.
 */
class StdioMcpTools internal constructor(
    private val host: () -> LinuxHost? = { LinuxHosts.current },
    private val container: () -> String = { if (Backstage.isInitialized) Backstage.environment.settings.linuxContainer else "" },
    private val store: () -> File? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val limits: StdioMcpLimits = StdioMcpLimits(),
    private val ttlMs: Long = 60 * 60_000L,
    /** Every running program occupies a thread of the Linux service. */
    private val maxRunning: Int = 5,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val servers = ConcurrentHashMap<String, StdioMcpServer>()
    private val refreshing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val room = Mutex()
    /** Servers whose program runs or starts, also those that are about to end and not in [servers]. Guarded by [room]. */
    private val occupying = HashSet<StdioMcpServer>()
    private val file = Mutex()

    /** The tools of the enabled [configured] servers, minus the ones switched off. Servers missing here are stopped. */
    suspend fun tools(configured: List<LocalMcpServer>): List<Tool> {
        retain(configured)
        if (host() == null) return emptyList()
        return configured.filter { it.enabled }.flatMap { s ->
            val server = server(s)
            if (server.listedAt == Long.MIN_VALUE || clock() - server.listedAt >= ttlMs) refreshLater(server)
            server.tools.orEmpty().filter { it.name !in s.disabledTools }.map { RemoteMcpTool(s.name.ifBlank { "linux" }, it, server.client) }
        }
    }

    /** Stops the programs of servers that are switched off, removed or configured differently in [configured], or run in another container than the chosen one. */
    suspend fun retain(configured: List<LocalMcpServer>) {
        val chosen = container()
        for ((id, server) in servers) {
            if (configured.any { it.id == id && it.enabled && server.sameProgram(it, chosen) }) continue
            if (servers.remove(id, server)) server.stop()
        }
    }

    /** Starts [s] if needed and returns the names of all its tools. Throws with a readable message. */
    suspend fun connect(s: LocalMcpServer): List<String> {
        val server = server(s)
        server.forgetFailures()
        return try {
            list(server).map { it.name }
        } finally {
            if (!s.enabled && servers.remove(s.id, server)) server.stop()
        }
    }

    private suspend fun server(s: LocalMcpServer): StdioMcpServer {
        val chosen = container()
        servers[s.id]?.let { if (it.sameProgram(s, chosen)) return it }
        val known = withContext(Dispatchers.IO) { stored(s, chosen) }
        val made = StdioMcpServer(s, chosen, scope, clock, limits, ::launch).also { it.tools = known }
        var old: StdioMcpServer? = null
        val current = servers.compute(s.id) { _, there -> if (there != null && there.sameProgram(s, chosen)) there else { old = there; made } }!!
        old?.stop()
        return current
    }

    private suspend fun list(server: StdioMcpServer): List<McpTool> {
        val tools = try { server.client.listTools() } catch (e: McpRemoteException) {
            if (host() == null) server.tools = null
            throw e
        }
        server.tools = tools
        server.listedAt = clock()
        withContext(Dispatchers.IO) { save(server, tools) }
        return tools
    }

    private fun refreshLater(server: StdioMcpServer) {
        val id = server.config.id
        if (!refreshing.add(id)) return
        scope.launch {
            // What went wrong is shown by Test in Settings and by a call of one of the tools.
            try { list(server) } catch (c: CancellationException) { throw c } catch (_: Exception) { } finally { refreshing.remove(id) }
        }
    }

    private suspend fun launch(server: StdioMcpServer): LinuxProcess {
        val linux = host() ?: throw LinuxUnavailable("Linux is not part of this build.")
        room.withLock {
            occupying.removeAll { !it.occupied }
            val others = occupying.filter { it !== server }
            if (others.size >= maxRunning) {
                (others.filter { it.idle && !it.reserved }.minByOrNull { it.lastUse } ?: throw McpRemoteException("$maxRunning MCP servers are already busy in Linux. Try again later.")).pause()
            }
            server.reserved = true
            occupying += server
        }
        val shell = LinuxShell.open(linux, server.container)
        return LinuxProcess.open(linux, shell.containerId, server.config.command, server.config.environment)
    }

    // ---- known tool lists --------------------------------------------------------------------------

    /** The command is stored as a hash: it may contain a password. Another container may hold another version of the program. */
    private fun fingerprint(s: LocalMcpServer, container: String): String =
        MessageDigest.getInstance("SHA-256").digest("$container\u0000${s.command}".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun read(): JSONObject = runCatching { store()?.takeIf { it.length() in 1..MAX_STORE }?.let { JSONObject(it.readText()) } }.getOrNull() ?: JSONObject()

    private suspend fun stored(s: LocalMcpServer, container: String): List<McpTool>? = file.withLock {
        val entry = read().optJSONObject(s.id)?.takeIf { it.optString("command") == fingerprint(s, container) } ?: return null
        val list = entry.optJSONArray("tools") ?: return null
        (0 until list.length()).mapNotNull(list::optJSONObject).map {
            McpTool(it.optString("name"), it.optString("description"), it.optJSONObject("schema") ?: JSONObject(),
                it.optBoolean("read_only"), it.optBoolean("destructive", true), it.optString("title").ifEmpty { null })
        }
    }

    private suspend fun save(server: StdioMcpServer, tools: List<McpTool>) = file.withLock {
        runCatching {
            val target = store() ?: return@runCatching
            val all = read()
            all.keys().asSequence().toList().forEach { if (!servers.containsKey(it)) all.remove(it) }
            all.put(server.config.id, JSONObject().put("command", fingerprint(server.config, server.container)).put("tools", JSONArray().apply {
                tools.forEach { put(JSONObject().put("name", it.name).put("description", it.description).put("schema", it.inputSchema)
                    .put("read_only", it.readOnly).put("destructive", it.destructive).put("title", it.title.orEmpty())) }
            }))
            val part = File(target.path + ".new")
            part.writeText(all.toString())
            if (!part.renameTo(target)) part.delete()
        }
        Unit
    }

    companion object {
        private const val MAX_STORE = 8L * 1_048_576

        /** The servers shared by the agent and Settings. */
        val shared: StdioMcpTools by lazy {
            StdioMcpTools(store = { if (Backstage.isInitialized) File(Backstage.context.filesDir, "linux-mcp-tools.json") else null })
        }
    }
}
