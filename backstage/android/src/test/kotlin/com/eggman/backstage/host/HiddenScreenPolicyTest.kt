package com.eggman.backstage.host

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class HiddenScreenPolicyTest {
    @Test fun launchRefusesAppsInUseOnOtherDisplays() {
        fun reason(id: Int, visible: Boolean = true) = HiddenScreenPolicy.launchRefusal(
            "app", 8, 4, mapOf(id to listOf(DesktopTask(123, "app", "Test app", id, visible = visible))),
        )
        assertTrue(reason(0)!!.contains("the phone"))
        assertTrue(reason(4)!!.contains("the desktop"))
        assertTrue(reason(6)!!.contains("another hidden screen"))
        assertNull(reason(8))
        assertNull(reason(0, visible = false))
        assertTrue(HiddenScreenPolicy.launchRefusal("app", 8, 3, mapOf(3 to null))!!.contains("Cannot verify"))
    }

    @Test fun anAppWaitingOnThePhoneKeepsItsWindowOrNeedsTheUsersYes() {
        fun app(display: Int) = listOf(DesktopTask(1, "app", "App", display, visible = false))
        fun launch(name: String, here: List<DesktopTask>, phone: List<DesktopTask>, singleTask: Boolean = false) =
            HiddenScreenPolicy.launch(name, here, phone, singleTask)
        assertEquals(HiddenScreenPolicy.Launch.OWN_TASK, launch("app", emptyList(), app(0)))
        assertEquals(HiddenScreenPolicy.Launch.TAKES_PHONE_TASK, launch("app", emptyList(), app(0), singleTask = true))
        assertEquals(HiddenScreenPolicy.Launch.PLAIN, launch("app", app(8), app(0), singleTask = true))
        assertEquals(HiddenScreenPolicy.Launch.PLAIN, launch("app", emptyList(), emptyList(), singleTask = true))
        assertEquals(HiddenScreenPolicy.Launch.PLAIN, launch("other", emptyList(), app(0)))
    }

    @Test fun everyDisplayHasItsOwnFocusSoThePhoneKeepsItsKeyboard() {
        assertTrue(HiddenScreenPolicy.flags(33, allowLocked = true).isEmpty())
        assertTrue(HiddenScreenPolicy.flags(34, allowLocked = true).all { it and LockedModeStatus.OWN_FOCUS != 0 })
    }

    @Test fun closesTasksBeforeReleasingDisplayAndFrameSink() = runBlocking {
        val calls = mutableListOf<String>()
        var tasks = listOf(4)
        assertTrue(HiddenScreenPolicy.close(
            tasks = { calls += "tasks"; tasks },
            remove = { calls += "remove $it" },
            wait = { calls += "wait"; tasks = emptyList() },
            release = { calls += "release"; true },
            closeSink = { calls += "sink" },
        ))
        assertEquals(listOf("tasks", "remove 4", "wait", "tasks", "release", "sink"), calls)
    }

    @Test fun retainsDisplayAndSinkWhenTaskInventoryIsUnavailable() = runBlocking {
        assertFalse(HiddenScreenPolicy.close(
            tasks = { null }, remove = { fail("remove $it") }, wait = {},
            release = { fail("release"); true }, closeSink = { fail("sink") },
        ))
    }

    @Test fun aDisplayGoesWithItsAppsOnlyWithoutPrivilegedAccessOrAfterRepeatedFailures() {
        assertFalse(HiddenScreenPolicy.removeWithTasks(privileged = true, failedCloses = 1))
        assertTrue(HiddenScreenPolicy.removeWithTasks(privileged = true, failedCloses = HiddenScreenPolicy.FORCE_AFTER))
        assertTrue(HiddenScreenPolicy.removeWithTasks(privileged = false, failedCloses = 1))
    }

    @Test fun blockedInputLaneDoesNotBlockAnotherDisplay() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = HiddenInputLane()
        val second = HiddenInputLane()
        val blocked = async { first.run { started.complete(Unit); release.await() } }
        try {
            withTimeout(1_000L) {
                started.await()
                assertEquals(42, second.run { 42 })
                assertFalse(blocked.isCompleted)
            }
        } finally {
            release.complete(Unit)
        }
    }

    @Test fun onlyOptedInDisplaysRequestUnlockAndAllRungsDestroyContent() {
        val without = HiddenScreenPolicy.flags(34, false)
        val with = HiddenScreenPolicy.flags(34, true)
        val group = LockedModeStatus.OWN_DISPLAY_GROUP or LockedModeStatus.ALWAYS_UNLOCKED
        assertEquals(0, without.first() and group)
        assertEquals(group, with.first() and group)
        assertTrue(with.all { it and HiddenScreenPolicy.DESTROY_CONTENT != 0 })
        assertTrue(without.all { it and (1 shl 9) == 0 })
        assertEquals(1080, HiddenScreenPolicy.geometry(2, 3200, 1440, 480).width)
    }
}
