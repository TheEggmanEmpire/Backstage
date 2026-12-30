package com.eggman.backstage.linux

import com.eggman.backstage.tools.ToolFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Linux commands that go on while the agent does something else. A command lives only as long as the call that started
 * its container, so each job holds that call open in [scope], which is the app's own and not the task's.
 */
class LinuxJobs(private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO), private val now: () -> Long = System::currentTimeMillis) {
    enum class State { RUNNING, FINISHED, TIMED_OUT, STOPPED, FAILED }

    inner class Job internal constructor(val chat: String, val command: String, private val shell: LinuxShell) {
        val id = "job-" + LinuxShell.newId().take(6)
        val startedMs = now()
        @Volatile var endedMs: Long? = null; private set
        @Volatile var state = State.RUNNING; private set
        @Volatile var exitCode: Int? = null; private set
        @Volatile private var kept: String? = null
        private val log = LinuxShell.newId()
        internal lateinit var worker: kotlinx.coroutines.Job

        internal suspend fun work(run: suspend (id: String) -> LinuxShell.Result) {
            var end = State.STOPPED
            try {
                val result = run(log)
                kept = result.output
                exitCode = result.exitCode.takeIf { !result.timedOut }
                end = if (result.timedOut) State.TIMED_OUT else State.FINISHED
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                end = State.FAILED
                kept = "The job could not run: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                withContext(NonCancellable) {
                    if (kept == null) kept = runCatching { shell.output(log, MAX_OUTPUT) }.getOrDefault("")
                    runCatching { shell.forget(log) }
                    endedMs = now()
                    state = end
                }
            }
        }

        /** What the job printed so far, cut in the middle when it is long. */
        suspend fun output(): String = kept ?: shell.output(log, MAX_OUTPUT).let { kept ?: it }

        suspend fun stop() = worker.cancelAndJoin()
    }

    private val jobs = ArrayList<Job>()

    /**
     * Starts [command] as a job of [chat]. [run] executes it with [LinuxShell.run] under the given id, by which the job
     * finds its output.
     */
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    fun start(chat: String, command: String, shell: LinuxShell, run: suspend (id: String) -> LinuxShell.Result): Job = synchronized(jobs) {
        val running = jobs.filter { it.state == State.RUNNING }
        if (running.size >= MAX_RUNNING) throw ToolFailure("$MAX_RUNNING background jobs are running already. Wait for one or stop one with linux_job.")
        jobs.filter { it.chat == chat && it.state != State.RUNNING }.dropLast(KEEP_FINISHED - 1).forEach(jobs::remove)
        Job(chat, command, shell).also { job ->
            // Started at once, so that a job stopped before its first step still records its end.
            job.worker = scope.launch(start = CoroutineStart.ATOMIC) { job.work(run) }
            jobs += job
        }
    }

    fun list(chat: String): List<Job> = synchronized(jobs) { jobs.filter { it.chat == chat } }

    fun get(chat: String, id: String): Job? = list(chat).firstOrNull { it.id == id }

    suspend fun stopAll(chat: String) {
        val mine = list(chat)
        mine.forEach { it.stop() }
        synchronized(jobs) { jobs.removeAll(mine.toSet()) }
    }

    companion object {
        const val MAX_RUNNING = 5
        const val MAX_OUTPUT = 28_000
        private const val KEEP_FINISHED = 10
        val shared = LinuxJobs()
    }
}
