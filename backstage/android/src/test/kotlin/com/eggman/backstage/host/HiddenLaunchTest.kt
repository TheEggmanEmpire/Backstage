package com.eggman.backstage.host

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenLaunchTest {
    @Test fun aBlockingLaunchSeesThatItsTaskWasStopped() = runBlocking {
        val started = CountDownLatch(1)
        val ended = CountDownLatch(1)
        var finished = false
        val task = launch(Dispatchers.Default) {
            try {
                HiddenLaunch.run {
                    started.countDown()
                    while (!HiddenLaunch.cancelled) Thread.sleep(5)
                    ended.countDown()
                }
                finished = true
            } catch (e: CancellationException) { throw e }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        task.cancel()
        assertTrue(ended.await(5, TimeUnit.SECONDS))
        task.join()
        assertFalse(finished)
    }

    @Test fun outsideALaunchNothingIsCancelled() = runBlocking {
        assertFalse(HiddenLaunch.cancelled)
        assertEquals(3, HiddenLaunch.run { 3 })
        assertFalse(HiddenLaunch.cancelled)
    }
}
