package com.eggman.backstage.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Opening an app blocks its thread for seconds and cannot be interrupted by cancelling a coroutine. Inside [run] the
 * launch sees through [cancelled] that the task that asked for it was stopped, and ends at its next step.
 */
object HiddenLaunch {
    private val caller = ThreadLocal<Job?>()

    val cancelled: Boolean get() = caller.get()?.isActive == false

    suspend fun <T> run(block: suspend () -> T): T {
        val job = currentCoroutineContext()[Job]
        val result = withContext(Dispatchers.IO + caller.asContextElement(job)) { block() }
        currentCoroutineContext().ensureActive()
        return result
    }
}
