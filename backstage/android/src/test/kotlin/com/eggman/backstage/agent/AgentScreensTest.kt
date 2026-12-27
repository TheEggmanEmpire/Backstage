package com.eggman.backstage.agent

import android.content.Intent
import android.graphics.Bitmap
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.host.DesktopTask
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost.Companion.MAIN_OWNER
import com.eggman.backstage.shell.ShellPresence
import com.eggman.backstage.ui.Fixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentScreensTest {
    private class Screen(override val owner: String, private val app: String) : HiddenScreen {
        override val displayId = 9
        override val width = 1080
        override val height = 2400
        override val densityDpi = 420
        override var open = true
        override suspend fun captureFrame(): Bitmap? = null
        override suspend fun tap(x: Float, y: Float) = true
        override suspend fun longPress(x: Float, y: Float, durationMs: Long) = true
        override suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) = true
        override suspend fun key(keyCode: Int, metaState: Int) = true
        override suspend fun typeText(text: String) = true
        override fun launchRefusal(packageName: String): String? = null
        override fun launchPackage(packageName: String) = true
        override fun launchIntent(intent: Intent) = true
        override fun tasks() = listOf(DesktopTask(1, app, app, 9))
        override suspend fun showOnPhone(taskId: Int) = true
        override suspend fun close() { open = false }
    }

    private val airbnb = Screen("user-1", "airbnb")
    private val maps = Screen("user-2", "maps")
    private val screens = AgentScreens { it.tasks()?.first()?.name }

    @Test fun theOnlyOpenScreenIsTheOneMeant() {
        assertSame(airbnb, screens.forWork(MAIN_OWNER, listOf(airbnb)))
        // It stays the agent's place when the user opens another one meanwhile.
        assertSame(airbnb, screens.forWork(MAIN_OWNER, listOf(airbnb, maps)))
        assertNull(screens.forWork("a1", listOf(maps)))
        assertNull(AgentScreens().forWork(MAIN_OWNER, emptyList()))
    }

    @Test fun severalScreensAreNamedInsteadOfGuessed() {
        val error = assertThrows(IllegalStateException::class.java) { screens.forWork(MAIN_OWNER, listOf(airbnb, maps)) }
        assertTrue(error.message!!.contains("user-1 (airbnb), user-2 (maps)"))
        assertTrue(screens.use(MAIN_OWNER, "user-2", listOf(airbnb, maps)))
        assertSame(maps, screens.forWork(MAIN_OWNER, listOf(airbnb, maps)))
        assertFalse(screens.use(MAIN_OWNER, "user-9", listOf(airbnb, maps)))
    }

    @Test fun anOpenAppIsUsedWhereItIsAndAnotherAppGetsTheAgentsOwnScreen() {
        assertSame(maps, screens.forLaunch(MAIN_OWNER, "maps", listOf(airbnb, maps)))
        // Neither another app nor a link covers what the user opened there.
        assertNull(screens.forLaunch(MAIN_OWNER, null, listOf(airbnb, maps)))
        assertSame(maps, screens.forLaunch(MAIN_OWNER, "maps", listOf(airbnb, maps)))
        assertNull(screens.forLaunch(MAIN_OWNER, "notes", listOf(airbnb, maps)))
        val own = Screen(MAIN_OWNER, "notes")
        assertNull(screens.forWork(MAIN_OWNER, listOf(airbnb, maps, own)))
    }

    @Test fun aFailedLaunchLeavesTheAgentWhereItWas() {
        val open = listOf(airbnb, maps, Screen(MAIN_OWNER, "notes"))
        screens.use(MAIN_OWNER, "user-2", open)
        assertNull(screens.forLaunch(MAIN_OWNER, "bank", open))
        assertTrue(screens.undoLaunch(MAIN_OWNER))
        assertSame(maps, screens.forWork(MAIN_OWNER, open))
        // Nothing to undo when the launch chose the same screen.
        assertSame(maps, screens.forLaunch(MAIN_OWNER, "maps", open))
        assertFalse(screens.undoLaunch(MAIN_OWNER))
    }

    @Test fun aRefusedCallDoesNotUndoTheLaunchBeforeIt() {
        val open = listOf(airbnb, maps)
        screens.use(MAIN_OWNER, "user-1", open)
        assertSame(maps, screens.forLaunch(MAIN_OWNER, "maps", open))
        assertSame(maps, screens.forWork(MAIN_OWNER, open))
        assertFalse(screens.undoLaunch(MAIN_OWNER))
        assertSame(maps, screens.forWork(MAIN_OWNER, open))
    }

    @Test fun aLaunchThatChoseNoScreenLeavesTheOneBeforeAlone() {
        val open = listOf(airbnb, maps)
        screens.forLaunch(MAIN_OWNER, "airbnb", open)
        assertSame(maps, screens.forLaunch(MAIN_OWNER, "maps", open))
        screens.settleLaunch(MAIN_OWNER)
        assertFalse(screens.undoLaunch(MAIN_OWNER))
        assertSame(maps, screens.forWork(MAIN_OWNER, open))
    }

    @Test fun twoAgentsNeverShareAScreen() {
        assertSame(airbnb, screens.forLaunch("a1", "airbnb", listOf(airbnb)))
        assertNull(screens.forLaunch(MAIN_OWNER, "airbnb", listOf(airbnb)))
        screens.forget("a1")
        assertSame(airbnb, screens.forLaunch(MAIN_OWNER, "airbnb", listOf(airbnb)))
    }

    @Test fun aClosedScreenIsReportedOnceInsteadOfReplaced() {
        screens.forWork(MAIN_OWNER, listOf(airbnb))
        airbnb.open = false
        assertThrows(IllegalStateException::class.java) { screens.forWork(MAIN_OWNER, emptyList()) }
        assertNull(screens.forWork(MAIN_OWNER, emptyList()))
    }

    @Test fun aScreenIsMarkedOnlyWhileAnAgentWorksThere() {
        fun state(status: TaskStatus, target: Target) =
            AgentState(current = Fixtures.snapshot(id = "t", status = status).copy(resolvedTarget = target))
        screens.worksOn(MAIN_OWNER, "user-1")
        assertEquals(MAIN_OWNER, screens.agentAt("user-1", state(TaskStatus.RUNNING, Target.HIDDEN)))
        assertNull(screens.agentAt("user-2", state(TaskStatus.RUNNING, Target.HIDDEN)))
        assertNull(screens.agentAt("user-1", state(TaskStatus.RUNNING, Target.DESKTOP)))
        assertNull(screens.agentAt("user-1", state(TaskStatus.SUCCEEDED, Target.HIDDEN)))
        screens.worksOn(MAIN_OWNER, MAIN_OWNER)
        assertNull(screens.agentAt("user-1", state(TaskStatus.RUNNING, Target.HIDDEN)))
    }

    @Test fun leavingTheAppPopsOutTheOnlyScreen() {
        fun out(target: Target, popOut: Boolean, vararg open: String) = ShellPresence.appScreenToPopOut(target, popOut, open.toList(), setOf("user-9"))
        assertEquals("user-1", out(Target.HIDDEN, true, "user-1"))
        assertNull(out(Target.HIDDEN, true, "user-1", "user-2"))
        assertNull(out(Target.DESKTOP, true, "user-1"))
        assertNull(out(Target.HIDDEN, false, "user-1"))
        assertNull(out(Target.HIDDEN, true, "user-9"))
    }
}
