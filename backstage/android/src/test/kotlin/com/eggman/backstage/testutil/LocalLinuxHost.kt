package com.eggman.backstage.testutil

import com.eggman.backstage.linux.LinuxHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Runs container scripts with this machine's own shell, so tests execute the real scripts. [home] is their HOME. */
class LocalLinuxHost(private val home: java.io.File) : LinuxHost {
    override val privileged = false
    val scripts = java.util.concurrent.CopyOnWriteArrayList<String>()
    override suspend fun containers() = listOf(LinuxHost.Container("c1", "Debian", "debian", installed = true))
    override suspend fun run(containerId: String, script: String, timeoutSeconds: Int): LinuxHost.Output = withContext(Dispatchers.IO) {
        scripts += script
        val out = java.io.File.createTempFile("linux", ".out", home)
        val process = ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true).redirectOutput(out)
            .redirectInput(java.io.File("/dev/null")).apply { environment()["HOME"] = home.path }.start()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds.toLong())
        while (process.isAlive && System.nanoTime() < end) kotlinx.coroutines.delay(20)
        val done = !process.isAlive
        if (!done) process.destroyForcibly()
        LinuxHost.Output(if (done) process.exitValue() else -1, out.readText().take(64_000).also { out.delete() })
    }
}
