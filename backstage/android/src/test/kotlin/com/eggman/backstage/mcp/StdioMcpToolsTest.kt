package com.eggman.backstage.mcp

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.data.LocalMcpServer
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.testutil.LocalLinuxHost
import com.eggman.backstage.testutil.Processes
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.TestToolContext
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.UntrustedTasks
import com.eggman.backstage.ui.settings.LocalMcpLogic
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File

/** Real server programs (python3) behind the real container scripts. */
class StdioMcpToolsTest {
    @get:Rule val folder = TemporaryFolder()
    /** A command that never starts must fail its test instead of holding up all others. */
    @get:Rule val limit: Timeout = Timeout.seconds(120)
    private val host by lazy { LocalLinuxHost(folder.root) }
    private val store by lazy { File(folder.root, "tools.json") }
    private val used = mutableListOf<StdioMcpTools>()
    @Volatile private var now = 1_000_000L

    @Before fun linuxOnly() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists() && File("/usr/bin/python3").exists())
    @After fun stopAll() = runBlocking { used.forEach { it.retain(emptyList()) } }

    private fun manager(limits: StdioMcpLimits = StdioMcpLimits(), maxRunning: Int = 5, linux: LinuxHost? = host) =
        StdioMcpTools({ linux }, { "" }, { store }, { now }, limits, maxRunning = maxRunning).also { used += it }

    /** Each start adds a line to starts.txt, each message to log.txt. */
    private val program = """
import json, os, sys, time
root = os.environ["ROOT"]
open(root + "/starts.txt", "a").write("x\n")
def send(o): sys.stdout.write(json.dumps(o) + "\n"); sys.stdout.flush()
print("Server starting, version {1}")
print("[not json")
for line in sys.stdin:
    m = json.loads(line)
    open(root + "/log.txt", "a").write(line)
    method, i = m.get("method"), m.get("id")
    if method == "initialize":
        send({"jsonrpc": "2.0", "id": 900, "method": "ping"})
        send({"jsonrpc": "2.0", "id": "r1", "method": "roots/list"})
        send({"jsonrpc": "2.0", "method": "notifications/message", "params": {"data": "hello"}})
        send({"jsonrpc": "2.0", "id": i, "result": {"protocolVersion": "2025-06-18", "serverInfo": {"name": "files"}, "capabilities": {}}})
    elif method == "tools/list":
        send({"jsonrpc": "2.0", "id": i, "result": {"tools": [
            {"name": n, "description": "d", "inputSchema": {"type": "object"}, "annotations": {"readOnlyHint": n == "echo"}} for n in ("echo", "die", "slow", "huge")]}})
    elif method == "tools/call":
        name, a = m["params"]["name"], m["params"]["arguments"]
        if name == "die": sys.stderr.write("fatal: token " + os.environ.get("TOKEN", "") + " refused\n"); sys.exit(3)
        if name == "slow": time.sleep(30)
        if name == "huge": sys.stdout.write('{"jsonrpc":"2.0","id":%d,"result":"' % i + "x" * 11000000 + '"}\n'); sys.stdout.flush(); continue
        send({"jsonrpc": "2.0", "id": i, "result": {"content": [{"type": "text", "text": a.get("text", "") + "|" + os.environ.get("TOKEN", "")}]}})
"""

    private fun server(id: String = "s1", environment: Map<String, String> = emptyMap()): LocalMcpServer {
        val file = File(folder.root, "server.py").apply { writeText(program) }
        return LocalMcpServer(id, "My Files", "python3 '${file.path}'", mapOf("ROOT" to folder.root.path) + environment)
    }
    private fun starts() = File(folder.root, "starts.txt").let { if (it.exists()) it.readLines().size else 0 }
    private fun log() = File(folder.root, "log.txt").readLines().map(::JSONObject)
    private suspend fun waitForTools(m: StdioMcpTools, vararg s: LocalMcpServer): List<Tool> = withTimeout(15_000) {
        while (m.tools(s.toList()).isEmpty()) delay(50)
        m.tools(s.toList())
    }
    private suspend fun call(tools: List<Tool>, name: String, text: String = "") =
        tools.first { it.name.endsWith("_$name") }.run(TestToolContext(), Args(JSONObject().put("text", text)))

    @Test fun toolsAreListedCalledAndTheProgramIsReused() = runBlocking {
        val m = manager()
        val s = server(environment = mapOf("TOKEN" to "s3cret'value"))
        assertEquals(listOf("echo", "die", "slow", "huge"), m.connect(s))
        val tools = m.tools(listOf(s))
        assertEquals("mcp_my_files_echo", tools.first().name)
        assertFalse(tools[0].mutating)
        assertTrue(tools[1].mutating)
        assertEquals("a \"b\"\nü|s3cret'value", call(tools, "echo", "a \"b\"\nü").text)
        assertEquals("2|s3cret'value", call(tools, "echo", "2").text)
        assertEquals(1, starts())
        assertTrue(host.scripts.none { "s3cret" in it || "server.py" in it })
        // The server's own requests: ping is answered, everything else is refused.
        assertEquals(0, log().first { it.opt("id") == 900 }.getJSONObject("result").length())
        assertEquals(-32601, log().first { it.opt("id") == "r1" }.getJSONObject("error").getInt("code"))
    }

    @Test fun aTaskStartNeverWaitsForAServer() = runBlocking {
        val m = manager()
        val s = server().copy(command = "sleep 2; " + server().command)
        val begin = System.nanoTime()
        assertTrue(m.tools(listOf(s)).isEmpty())
        assertTrue((System.nanoTime() - begin) / 1_000_000 < 1_000)
        assertEquals(4, waitForTools(m, s).size)
        // The next app start knows the list before the program runs.
        val later = manager(linux = object : LinuxHost by host {
            override suspend fun containers(): List<LinuxHost.Container> { delay(60_000); return emptyList() }
        })
        assertEquals(4, later.tools(listOf(s)).size)
        assertTrue(later.tools(listOf(s.copy(command = "other"))).isEmpty())
        assertFalse("server.py" in store.readText())
    }

    @Test fun switchedOffToolsAndServersAreNotOffered() = runBlocking {
        val m = manager()
        val s = server()
        m.connect(s)
        assertEquals(3, m.tools(listOf(s.copy(disabledTools = setOf("die")))).size)
        val tools = m.tools(listOf(s))
        assertTrue(m.tools(listOf(s.copy(enabled = false))).isEmpty())
        val r = call(tools, "echo")
        assertTrue(r.isError)
        assertTrue(r.text, "switched off" in r.text)
        assertEquals(1, starts())
        assertTrue(manager(linux = null).tools(listOf(s)).isEmpty())
    }

    @Test fun aProgramThatEndedStartsAgainAndItsErrorHidesSecrets() = runBlocking {
        val m = manager()
        val s = server(environment = mapOf("TOKEN" to "s3cretvalue"))
        m.connect(s)
        val tools = m.tools(listOf(s))
        val dead = call(tools, "die")
        assertTrue(dead.isError)
        assertTrue(dead.text, "may have taken effect" in dead.text && "fatal: token ••• refused" in dead.text)
        assertEquals("again|s3cretvalue", call(tools, "echo", "again").text)
        assertEquals(2, starts())
    }

    @Test fun aServerThatFailsIsNotStartedAgainAtOnce() = runBlocking {
        val m = manager()
        val s = LocalMcpServer("bad", "Bad", "echo x >> '${folder.root.path}/starts.txt'; echo 'package not found' >&2; exit 1")
        val e = assertThrows(McpRemoteException::class.java) { runBlocking { m.connect(s) } }
        assertTrue(e.message!!, "package not found" in e.message!!)
        val client = m.tools(listOf(s)).also { delay(500) }
        assertTrue(client.isEmpty())
        assertEquals(1, starts())
        now += 3_000
        m.tools(listOf(s))
        withTimeout(10_000) { while (starts() < 2) delay(50) }
        // Test in Settings does not wait for the pause.
        assertThrows(McpRemoteException::class.java) { runBlocking { m.connect(s) } }
        assertEquals(3, starts())
    }

    @Test fun anUnusedProgramStopsAndComesBackWhenNeeded() = runBlocking {
        val m = manager(StdioMcpLimits(idleMs = 200))
        val s = server()
        m.connect(s)
        val tools = m.tools(listOf(s))
        now += 1_000
        delay(500)
        withTimeout(10_000) { while (Processes.running("${folder.root.path}/server.py")) delay(50) }
        assertEquals("x|", call(tools, "echo", "x").text)
        assertEquals(2, starts())
    }

    @Test fun anOldProgramIsReplacedBetweenCalls() = runBlocking {
        val m = manager(StdioMcpLimits(idleMs = Long.MAX_VALUE / 4))
        val s = server()
        m.connect(s)
        val tools = m.tools(listOf(s))
        now += 51 * 60_000
        assertEquals("x|", call(tools, "echo", "x").text)
        assertEquals(2, starts())
    }

    @Test fun onlyAFewProgramsRunAtTheSameTime() = runBlocking {
        val m = manager(maxRunning = 1)
        val a = server("a"); val b = server("b")
        m.connect(a)
        now += 10
        m.connect(b)
        assertEquals("x|", call(m.tools(listOf(a, b)).take(4), "echo", "x").text)
        assertEquals(3, starts())
    }

    @Test fun timeoutCancellationAndOversizedMessages() = runBlocking {
        val m = manager(StdioMcpLimits(callMs = 700))
        val s = server()
        m.connect(s)
        val tools = m.tools(listOf(s))
        val slow = call(tools, "slow")
        assertTrue(slow.text, slow.isError && "may have completed" in slow.text)
        m.retain(emptyList())

        val other = manager()
        other.connect(s)
        val t = other.tools(listOf(s))
        val job = launch { call(t, "slow") }
        delay(300)
        withTimeout(2_000) { job.cancelAndJoin() }
        other.retain(emptyList())

        val third = manager()
        third.connect(s)
        val big = call(third.tools(listOf(s)), "huge")
        assertTrue(big.text, big.isError && "larger than 10 MB" in big.text)
    }

    @Test fun tasksOfSomeoneElseAskLikeForRemoteServers() = runBlocking {
        val m = manager()
        val s = server()
        m.connect(s)
        val tool = m.tools(listOf(s)).first()
        assertNotNull(UntrustedTasks.question(TaskRequest("x", Source.RULE), tool, JSONObject()))
        assertNull(UntrustedTasks.question(TaskRequest("x", Source.CHAT), tool, JSONObject()))
    }

    @Test fun theEditorNeverShowsStoredValues() {
        val stored = mapOf("TOKEN" to "abc=def", "URL" to "http://x")
        val text = LocalMcpLogic.environmentText(stored)
        assertFalse("abc" in text || "http" in text)
        assertEquals(stored, LocalMcpLogic.environment(text, stored).values)
        assertEquals(mapOf("TOKEN" to "abc=def", "NEW" to "a=b c"), LocalMcpLogic.environment(text.lines().first() + "\n\nexport NEW=a=b c", stored).values)
        assertNotNull(LocalMcpLogic.environment("OTHER=${LocalMcpLogic.MASK}", stored).problem)
        for (bad in listOf("no value", "1A=x", "A B=x", "-x=1", "=x")) assertNotNull(bad, LocalMcpLogic.environment(bad, stored).problem)
        assertEquals("A=•••\nB\nC=", LocalMcpLogic.hidden("A=x=y\nB\nC="))
        assertNotNull(LocalMcpLogic.commandProblem(" "))
        assertEquals("server-files", LocalMcpLogic.upsert(emptyList(), LocalMcpServer("", " ", " npx -y @scope/server-files ")).single().name)
    }

    @Test fun anotherContainerGetsAProgramOfItsOwn() = runBlocking {
        val places = java.util.concurrent.CopyOnWriteArrayList<String>()
        val two = object : LinuxHost by host {
            override suspend fun containers() = listOf("c1", "c2").map { LinuxHost.Container(it, it, "debian", installed = true) }
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output {
                if ("/dev/tcp" in script) places += containerId
                return host.run(containerId, script, timeoutSeconds)
            }
        }
        var chosen = "c1"
        val m = StdioMcpTools({ two }, { chosen }, { store }, { now }).also { used += it }
        val s = server()
        m.connect(s)
        val old = m.tools(listOf(s))
        chosen = "c2"
        // The list of the other container's program is not taken over.
        assertTrue(m.tools(listOf(s)).isEmpty())
        assertTrue(call(old, "echo").isError)
        assertEquals("x|", call(waitForTools(m, s), "echo", "x").text)
        assertEquals(listOf("c1", "c2"), places.toList())
    }

    @Test fun programsThatStartAtTheSameTimeCountAsRunning() = runBlocking {
        val open = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val slow = object : LinuxHost by host {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output {
                if ("/dev/tcp" !in script) return host.run(containerId, script, timeoutSeconds)
                most.accumulateAndGet(open.incrementAndGet(), ::maxOf)
                try { delay(500); return host.run(containerId, script, timeoutSeconds) } finally { open.decrementAndGet() }
            }
        }
        val m = manager(maxRunning = 2, linux = slow)
        val results = (1..5).map { async(kotlinx.coroutines.Dispatchers.IO) { runCatching { m.connect(server("s$it")) } } }.map { it.await() }
        assertEquals(2, results.count { it.isSuccess })
        assertEquals(2, most.get())
        assertTrue(results.filter { it.isFailure }.all { "busy" in it.exceptionOrNull()!!.message!! })
        // A start that failed gives its place back.
        val bad = LocalMcpServer("bad", "Bad", "exit 1")
        now += 10
        repeat(3) { assertTrue(runCatching { m.connect(bad) }.isFailure) }
        m.retain(emptyList())
        assertEquals(4, m.connect(server("last")).size)
    }
}
