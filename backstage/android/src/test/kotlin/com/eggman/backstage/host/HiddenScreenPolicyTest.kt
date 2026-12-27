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
        assertTrue(reason(6)!!.contains("another per-app screen"))
        assertNull(reason(8))
        assertNull(reason(0, visible = false))
        assertNull(HiddenScreenPolicy.launchRefusal("app", 8, 4,
            mapOf(0 to listOf(DesktopTask(1, "app", "App", 0, visible = true))), singleTask = false))
        assertTrue(HiddenScreenPolicy.launchRefusal("app", 8, 3, mapOf(3 to null))!!.contains("Cannot verify"))
    }

    @Test fun anAppWaitingOnThePhoneKeepsItsWindowOrIsBorrowed() {
        fun app(display: Int) = listOf(DesktopTask(1, "app", "App", display, visible = false))
        fun launch(name: String, here: List<DesktopTask>, phone: List<DesktopTask>, singleTask: Boolean = false) =
            HiddenScreenPolicy.launch(name, here, phone, singleTask)
        assertEquals(HiddenScreenPolicy.Launch.OWN_TASK, launch("app", emptyList(), app(0)))
        assertEquals(HiddenScreenPolicy.Launch.BORROW, launch("app", emptyList(), app(0), singleTask = true))
        assertEquals(HiddenScreenPolicy.Launch.PLAIN, launch("app", app(8), app(0), singleTask = true))
        assertEquals(HiddenScreenPolicy.Launch.PLAIN, launch("app", emptyList(), emptyList(), singleTask = true))
        assertEquals(HiddenScreenPolicy.Launch.PLAIN, launch("other", emptyList(), app(0)))
    }

    @Test fun everyDisplayHasItsOwnFocusSoThePhoneKeepsItsKeyboard() {
        assertTrue(HiddenScreenPolicy.rungs(33, allowLocked = true).isEmpty())
        assertTrue(HiddenScreenPolicy.rungs(34, allowLocked = true).all { it.flags and LockedModeStatus.OWN_FOCUS != 0 })
    }

    @Test fun theKindThatWorkedIsTriedFirstAndTriedKindsAreLeftOut() {
        fun kinds(preferred: HiddenScreenPolicy.Kind? = null, except: Set<HiddenScreenPolicy.Kind> = emptySet()) =
            HiddenScreenPolicy.rungs(36, false, preferred, except).map { it.kind }.distinct()
        assertEquals(HiddenScreenPolicy.Kind.entries, kinds())
        assertEquals(HiddenScreenPolicy.Kind.SHARED_POWER, kinds(HiddenScreenPolicy.Kind.SHARED_POWER).first())
        assertEquals(3, kinds(HiddenScreenPolicy.Kind.SHARED_POWER).size)
        assertEquals(listOf(HiddenScreenPolicy.Kind.DECORATED),
            kinds(except = setOf(HiddenScreenPolicy.Kind.OWN_POWER, HiddenScreenPolicy.Kind.SHARED_POWER)))
        assertTrue(kinds(except = HiddenScreenPolicy.Kind.entries.toSet()).isEmpty())
    }

    @Test fun aPlainAppStartNamesActionCategoryAndFlagsAndAnyOtherStartItsUri() {
        assertEquals(listOf("am", "start", "--display", "8", "--windowingMode", "1", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", "-f", "0x18000000", "-n", "com.app/.Main"),
            HiddenScreenPolicy.startCommand(8, "com.app/.Main", 0x18000000, "android.intent.action.MAIN",
                setOf("android.intent.category.LAUNCHER"), null).toList())
        assertEquals(listOf("am", "start", "--display", "8", "--windowingMode", "1", "-n", "com.app/.Main", "intent:#Intent;end"),
            HiddenScreenPolicy.startCommand(8, "com.app/.Main", 1, "x", setOf("y"), "intent:#Intent;end").toList())
    }

    @Test fun aStartThatOnlyPrintsItsErrorCountsAsFailed() {
        assertFalse(HiddenScreenPolicy.startFailed(true, "Starting: Intent { cmp=com.app/.ErrorActivity }"))
        assertTrue(HiddenScreenPolicy.startFailed(true, "Starting: Intent { }\nError type 3\nError: Activity class does not exist."))
        assertTrue(HiddenScreenPolicy.startFailed(false, ""))
    }

    @Test fun userScreensGetTheirOwnFreeNames() {
        assertEquals("user-1", HiddenScreenHost.nextUserOwner(listOf("main")))
        assertEquals("user-2", HiddenScreenHost.nextUserOwner(listOf("user-1", "user-3")))
        assertTrue(HiddenScreenHost.isUsers("user-2"))
        assertFalse(HiddenScreenHost.isUsers(HiddenScreenHost.MAIN_OWNER))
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
        val without = HiddenScreenPolicy.rungs(34, false).map { it.flags }
        val with = HiddenScreenPolicy.rungs(34, true).map { it.flags }
        val group = LockedModeStatus.OWN_DISPLAY_GROUP or LockedModeStatus.ALWAYS_UNLOCKED
        assertTrue(without.all { it and LockedModeStatus.ALWAYS_UNLOCKED == 0 })
        assertEquals(group, with.first() and group)
        assertTrue(with.all { it and HiddenScreenPolicy.DESTROY_CONTENT != 0 })
        // System decorations bring a launcher and taskbar: only the last resort asks for them.
        assertTrue(HiddenScreenPolicy.rungs(34, true).all { (it.flags and (1 shl 9) != 0) == (it.kind == HiddenScreenPolicy.Kind.DECORATED) })
        assertEquals(1080, HiddenScreenPolicy.geometry(2, 3200, 1440, 480).width)
    }
}
