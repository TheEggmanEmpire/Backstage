package com.eggman.backstage.companion

import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class DesktopKeyDecision(private val uptimeMillis: () -> Long) : AutoCloseable {
    // A wedged Binder transaction occupies only this worker. Subsequent decisions fail open without queuing.
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, SynchronousQueue()) { task ->
        Thread(task, "Backstage-desktop-key").apply { isDaemon = true }
    }

    fun decide(deadlineUptimeMs: Long, callback: () -> Boolean): Boolean {
        if (uptimeMillis() >= deadlineUptimeMs) return false
        val task = FutureTask { uptimeMillis() < deadlineUptimeMs && callback() }
        return try {
            worker.execute(task)
            val remaining = deadlineUptimeMs - uptimeMillis()
            remaining > 0L && task.get(remaining, TimeUnit.MILLISECONDS) && uptimeMillis() < deadlineUptimeMs
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: TimeoutException) {
            false
        } catch (_: RejectedExecutionException) {
            false
        } catch (_: ExecutionException) {
            false
        } catch (_: CancellationException) {
            false
        } finally {
            task.cancel(false)
        }
    }

    override fun close() {
        worker.shutdownNow()
    }
}
