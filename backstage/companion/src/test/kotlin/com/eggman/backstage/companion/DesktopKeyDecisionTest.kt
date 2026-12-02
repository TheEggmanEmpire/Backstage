package com.eggman.backstage.companion

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopKeyDecisionTest {
    @Test fun anExpiredDecisionNeverInvokesTheCallback() {
        DesktopKeyDecision { 100L }.use { decision ->
            val invoked = AtomicBoolean()
            assertFalse(decision.decide(100L) { invoked.set(true); true })
            assertFalse(invoked.get())
        }
    }

    @Test fun aBlockedCallbackFailsOpenAndAnotherKeyIsNotQueued() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun clock() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
        DesktopKeyDecision(::clock).use { decision ->
            try {
                assertFalse(decision.decide(clock() + 250L) {
                    entered.countDown()
                    release.await(2, TimeUnit.SECONDS)
                    true
                })
                assertTrue(entered.await(0, TimeUnit.MILLISECONDS))
                val invoked = AtomicBoolean()
                assertFalse(decision.decide(clock() + 250L) { invoked.set(true); true })
                assertFalse(invoked.get())
            } finally {
                release.countDown()
            }
        }
    }

    @Test fun aTimelyHandledKeyReturnsTrue() {
        DesktopKeyDecision { 100L }.use { decision ->
            assertTrue(decision.decide(1_100L) { true })
        }
    }
}
