package com.eggman.backstage.linux

import com.eggman.backstage.testutil.LocalLinuxHost
import com.eggman.backstage.testutil.Processes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.Socket

class LinuxProcessTest {
    @get:Rule val folder = TemporaryFolder()
    private val host by lazy { LocalLinuxHost(folder.root) }

    @Before fun linuxOnly() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())

    private suspend fun open(command: String, environment: Map<String, String> = emptyMap(), directory: String? = null) =
        LinuxProcess.open(host, "c1", command, environment, directory)
    private suspend fun all(p: LinuxProcess) = p.blocking { p.input.readBytes() }
    private fun running(mark: String) = Processes.running(mark)
    private suspend fun waitUntil(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(50) }
    /** The files of the one process a test started. */
    private fun leftovers(): List<String> {
        val id = Regex("/tmp/\\.backstage-run/([0-9a-f]{20})\\.pid").find(host.scripts.first())!!.groupValues[1]
        return File(LinuxShell.RUN).list().orEmpty().filter { it.startsWith(id) }
    }

    @Test fun bytesGoThroughUnchangedInBothDirections() = runBlocking {
        val p = open("cat")
        val data = ByteArray(300_000) { (it * 31).toByte() }
        val back = async(Dispatchers.IO) { p.input.readBytes() }
        p.blocking { p.output.write(data) }
        p.finishInput()
        assertArrayEquals(data, back.await())
        assertEquals(0, p.exit().exitCode)
        assertFalse(p.running)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun commandAndEnvironmentStayOutOfTheProcessArguments() = runBlocking {
        val p = open("echo \"\$KEY|\$(pwd)\"; tr '\\0' ' ' < /proc/\$\$/cmdline", mapOf("KEY" to "sec'ret \$x\nü"), folder.root.path)
        val text = String(all(p))
        assertTrue(text, text.startsWith("sec'ret \$x\nü|${folder.root.path}\n"))
        assertFalse(text.substringAfter('|').contains("sec'ret"))
        assertTrue(host.scripts.none { "KEY" in it || "sec" in it.replace("seconds", "") })
        p.close()
    }

    @Test fun errorOutputAndExitCodeAreReported() = runBlocking {
        val p = open("echo out; echo 'it went wrong' >&2; exit 7")
        assertEquals("out\n", String(all(p)))
        assertEquals(7, p.exit().exitCode)
        assertEquals("it went wrong", p.errorText())
        p.close()
    }

    @Test fun errorOutputOfARunningProgramKeepsItsEnd() = runBlocking {
        val p = open("seq 1 400000 >&2; echo last words >&2; echo ready; sleep 60")
        p.blocking { p.input.read() }
        delay(300)
        val text = p.errorText()
        assertTrue(text, text.endsWith("400000\nlast words"))
        assertTrue(text.length <= 4_000)
        p.close()
    }

    @Test fun closeEndsEverythingTheProgramStarted() = runBlocking {
        val mark = "sleep 3141.${System.nanoTime()}"
        val p = open("$mark & $mark & echo ready; wait")
        p.blocking { p.input.read() }
        try { waitUntil { running(mark) } } finally { p.close() }
        waitUntil { !running(mark) }
        waitUntil { leftovers().isEmpty() }
        assertFalse(p.running)
    }

    @Test fun aProgramThatIgnoresTheRequestToStopIsKilled() = runBlocking {
        val p = open("trap '' TERM; mkdir \"\$backstage_dir\"; echo x > \"\$backstage_dir/private\"; echo ready; while :; do sleep 2718.28; done")
        p.blocking { p.input.read() }
        p.close()
        waitUntil { !running("sleep 2718.28") }
        waitUntil { leftovers().isEmpty() }
    }

    @Test fun cancellingAReadEndsAtOnce() = runBlocking {
        val p = open("sleep 1618.03")
        val job = launch { p.blocking { p.input.read() } }
        delay(300)
        withTimeout(2_000) { job.cancelAndJoin() }
        p.close()
        waitUntil { !running("sleep 1618.03") }
    }

    @Test fun theTimeLimitOfLinuxCountsAsClosed() = runBlocking {
        val short = object : LinuxHost by host {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) = host.run(containerId, script, minOf(timeoutSeconds, 2))
        }
        val p = LinuxProcess.open(short, "c1", "sleep 1414.21")
        assertEquals(-1, withTimeout(15_000) { p.exit() }.exitCode)
        assertFalse(p.running)
        waitUntil { !running("sleep 1414.21") }
    }

    @Test fun strangersOnThePortDoNotTakeThePlaceOfTheProgram() = runBlocking {
        val strangers = object : LinuxHost by host {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output {
                val port = Regex("/dev/tcp/127\\.0\\.0\\.1/(\\d+)").find(script)?.groupValues?.get(1)?.toInt()
                if (port != null) {
                    Socket("127.0.0.1", port).use { it.getOutputStream().write(("0".repeat(64) + "\n").toByteArray()); assertEquals(-1, it.getInputStream().read()) }
                    Socket("127.0.0.1", port) // says nothing
                    Socket("127.0.0.1", port).close()
                }
                return host.run(containerId, script, timeoutSeconds)
            }
        }
        val p = LinuxProcess.open(strangers, "c1", "echo mine")
        assertEquals("mine\n", String(all(p)))
        p.close()
    }

    @Test fun aLinuxThatCannotStartIsReportedAtOnce() {
        val broken = object : LinuxHost by host {
            override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output = throw LinuxUnavailable("No service")
        }
        val e = assertThrows(LinuxProcessError::class.java) { runBlocking { LinuxProcess.open(broken, "c1", "true") } }
        assertTrue(e.message!!, "No service" in e.message!!)
    }

    @Test fun invalidInputIsRefusedBeforeAnythingRuns() {
        assertThrows(IllegalArgumentException::class.java) { runBlocking { open("echo \u0000") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { open("true", mapOf("A;B" to "x")) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { open("x".repeat(LinuxProcess.MAX_COMMAND + 1)) } }
        assertTrue(host.scripts.isEmpty())
    }

    @Test fun aTokenThatIsUsedTwiceEndsTheProgram() = runBlocking {
        for (first in listOf(true, false)) {
            val copy = LocalLinuxHost(folder.root)
            var thief: Socket? = null
            val watched = object : LinuxHost by copy {
                override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output {
                    val port = Regex("/dev/tcp/127\\.0\\.0\\.1/(\\d+)").find(script)?.groupValues?.get(1)?.toInt()
                    if (port == null) return copy.run(containerId, script, timeoutSeconds)
                    val token = Regex("[0-9a-f]{64}").find(script)!!.value
                    fun steal() { thief = Socket("127.0.0.1", port).apply { getOutputStream().write("$token\n".toByteArray()) } }
                    if (first) { steal(); delay(300) }
                    return kotlinx.coroutines.coroutineScope {
                        val run = async { copy.run(containerId, script, timeoutSeconds) }
                        if (!first) { delay(1_500); steal() }
                        run.await()
                    }
                }
            }
            val mark = File(folder.root, "ran-$first")
            val p = LinuxProcess.open(watched, "c1", "echo ready; sleep 4; touch '${mark.path}'")
            val end = withTimeout(10_000) { p.exit() }
            assertEquals(LinuxHost.Output(126, LinuxProcess.STOLEN), end)
            assertFalse(p.running)
            delay(3_000)
            assertFalse(mark.exists())
            // The thief's connection is closed as well.
            thief!!.use { s -> s.soTimeout = 5_000; runCatching { s.getInputStream().readBytes() } }
            p.close()
        }
    }
}
