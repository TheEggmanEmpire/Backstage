package com.eggman.backstage.linux

import com.eggman.backstage.testutil.LocalLinuxHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LinuxShellTest {
    @get:Rule val folder = TemporaryFolder()
    private val shell by lazy { LinuxShell(LocalLinuxHost(folder.root), "c1") }

    @Before fun linuxOnly() = assumeTrue(File("/usr/bin/setsid").exists() && File("/bin/bash").exists())

    @Test fun runsInTheDirectoryWithTheEnvironmentAndReportsTheExitCode() = runBlocking {
        val r = shell.run("pwd; echo \"\$KEY\"; echo 'it'\\''s' >&2; exit 3", folder.root.path, mapOf("KEY" to "a 'b' \$c"))
        assertEquals(3, r.exitCode)
        assertEquals("${folder.root.path}\na 'b' \$c\nit's", r.output)
        assertFalse(r.timedOut)
    }

    @Test fun longOutputKeepsItsStartAndEnd() = runBlocking {
        val r = shell.run("seq 1 100000", maxOutput = 2_000)
        assertTrue(r.truncated)
        assertTrue(r.output.startsWith("1\n2\n"))
        assertTrue(r.output.endsWith("100000"))
        assertTrue(r.output.length < 2_100)
    }

    @Test fun timeoutEndsTheCommandAndKeepsItsOutput() = runBlocking {
        val mark = File(folder.root, "late")
        val r = shell.run("echo started; sleep 3; touch ${mark.path}", timeoutSeconds = 1)
        assertTrue(r.timedOut)
        assertEquals("started", r.output)
        delay(3_000)
        assertFalse(mark.exists())
    }

    @Test fun cancellingEndsTheCommandAndItsChildren() = runBlocking {
        val mark = File(folder.root, "late")
        val job = async(Dispatchers.IO) { shell.run("(sleep 2; touch ${mark.path}) & wait") }
        delay(600)
        job.cancelAndJoin()
        delay(2_200)
        assertFalse(mark.exists())
    }

    @Test fun writesAndReadsAnyBytes() = runBlocking {
        val path = File(folder.root, "new dir/it's.bin").path
        val bytes = ByteArray(200_000) { (it * 31).toByte() }
        shell.write(path, bytes)
        assertArrayEquals(bytes, File(path).readBytes())
        assertArrayEquals(bytes, shell.read(path).bytes)
        val part = shell.read(path, offset = 100, limit = 50)
        assertArrayEquals(bytes.copyOfRange(100, 150), part.bytes)
        assertEquals(200_000L, part.size)
        shell.write(path, ByteArray(0))
        assertEquals(0, shell.read(path).bytes.size)
    }

    @Test fun replacingAFileKeepsItsModeAndLink() = runBlocking {
        val real = File(folder.root, "real.sh").apply { writeText("old"); setExecutable(true) }
        val link = File(folder.root, "link")
        java.nio.file.Files.createSymbolicLink(link.toPath(), real.toPath())
        shell.write(link.path, "new".toByteArray())
        assertTrue(java.nio.file.Files.isSymbolicLink(link.toPath()))
        assertEquals("new", real.readText())
        assertTrue(real.canExecute())
    }

    @Test fun missingFilesAreReported() {
        val error = runCatching { runBlocking { shell.read("/nonexistent/file") } }.exceptionOrNull()
        assertTrue(error is LinuxFileError && "No such file" in error.message!!)
    }

    /** [local] where nothing larger than [blocks] of 512 bytes can be written while a file is replaced. */
    private fun full(local: LocalLinuxHost, blocks: Int, then: String = "") = object : LinuxHost by local {
        override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) =
            local.run(containerId, if (".saved" in script) "trap '' XFSZ\n$then\nulimit -f $blocks\n$script" else script, timeoutSeconds)
    }

    @Test fun aFailedReplacementLeavesTheOldContent() {
        val local = LocalLinuxHost(folder.root)
        val file = File(folder.root, "notes").apply { writeText("old\n".repeat(1_000)) }
        val error = runCatching { runBlocking { LinuxShell(full(local, 64), "c1").write(file.path, ByteArray(200_000) { 7 }) } }.exceptionOrNull()
        assertTrue("$error", error is LinuxFileError && "has its old content" in error.message!!)
        assertEquals("old\n".repeat(1_000), file.readText())
        val fresh = File(folder.root, "fresh")
        assertTrue(runCatching { runBlocking { LinuxShell(full(local, 64), "c1").write(fresh.path, ByteArray(200_000) { 7 }) } }.isFailure)
        assertFalse(fresh.exists())
        assertTrue(leftovers(local).isEmpty())
    }

    @Test fun withoutRoomForACopyTheFileIsNotTouched() {
        val local = LocalLinuxHost(folder.root)
        val file = File(folder.root, "big").apply { writeBytes(ByteArray(200_000) { 5 }) }
        val error = runCatching { runBlocking { LinuxShell(full(local, 64), "c1").write(file.path, "x".toByteArray()) } }.exceptionOrNull()
        assertTrue("$error", error is LinuxFileError && "was not changed" in error.message!!)
        assertArrayEquals(ByteArray(200_000) { 5 }, file.readBytes())
        assertTrue(leftovers(local).isEmpty())
    }

    /** What the runs of [local] left in the folder for working files. */
    private fun leftovers(local: LocalLinuxHost): List<String> {
        val ids = local.scripts.flatMap { s -> Regex("/tmp/\\.backstage-run/([0-9a-f]{20})\\.").findAll(s).map { it.groupValues[1] } }.toSet()
        return File(LinuxShell.RUN).list().orEmpty().filter { it.substringBefore('.') in ids }
    }

    @Test fun endlessOutputTakesLittleRoomWhileTheCommandRuns() = runBlocking {
        val local = LocalLinuxHost(folder.root)
        val id = LinuxShell.newId()
        val done = File(folder.root, "done")
        val job = async(Dispatchers.IO) {
            LinuxShell(local, "c1").run("echo begin; head -c 60000000 /dev/zero | tr '\\0' x; echo; echo end; touch ${done.path}; sleep 2; exit 6", maxOutput = 2_000, id = id)
        }
        var most = 0L
        while (!job.isCompleted) {
            most = maxOf(most, File(LinuxShell.RUN).listFiles().orEmpty().filter { it.name.startsWith(id) }.sumOf { it.length() })
            delay(20)
        }
        assertTrue("$most", done.exists() && most in 1L..8_000_000L)
        val r = job.await()
        assertEquals(6, r.exitCode)
        assertTrue(r.truncated && r.output.startsWith("begin\nxxx") && r.output.endsWith("x\nend"))
        assertTrue(r.output.length < 2_100)
        assertTrue(leftovers(local).isEmpty())
    }

    @Test fun manySmallLinesAreAllKept() = runBlocking {
        val r = shell.run("for i in \$(seq 1 3000); do echo \$i; done", maxOutput = 60_000)
        assertFalse(r.truncated)
        assertEquals((1..3000).joinToString("\n"), r.output)
    }

    @Test fun outputIsReadableWhileTheCommandRunsAndAfterItWasCancelled() = runBlocking {
        val id = LinuxShell.newId()
        val job = async(Dispatchers.IO) { shell.run("echo one; sleep 30", id = id) }
        withTimeout(10_000) { while (shell.output(id, 2_000) != "one") delay(50) }
        job.cancelAndJoin()
        delay(500)
        assertEquals("one", shell.output(id, 2_000))
        shell.forget(id)
        assertEquals("", shell.output(id, 2_000))
    }

    @Test fun aProgramLeftInTheBackgroundDoesNotHoldTheCommand() = runBlocking {
        val mark = File(folder.root, "later")
        val begin = System.nanoTime()
        val r = shell.run("(sleep 4; echo more; echo more; touch ${mark.path}) & echo started")
        assertEquals("started", r.output)
        assertTrue((System.nanoTime() - begin) / 1_000_000 < 3_800)
        withTimeout(10_000) { while (!mark.exists()) delay(50) }
    }

    @Test fun aPrivateCommandIsNotInProcessArguments() = runBlocking {
        val local = LocalLinuxHost(folder.root)
        val r = LinuxShell(local, "c1").runPrivately("echo hidden-word; echo bad >&2; cat; exit 3", 20)
        assertEquals(3, r.exitCode)
        assertEquals("hidden-word\nbad", r.output)
        assertTrue(local.scripts.none { "hidden-word" in it })
        assertTrue(LinuxShell(local, "c1").runPrivately("echo x; sleep 20", 1).run { timedOut && output == "x" })
    }
}
