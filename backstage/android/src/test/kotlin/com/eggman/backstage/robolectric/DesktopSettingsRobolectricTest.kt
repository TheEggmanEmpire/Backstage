package com.eggman.backstage.robolectric

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.host.DesktopHostExtras
import com.eggman.backstage.notify.SessionNotification
import com.eggman.backstage.shell.ShellMenu
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.surfaces.FakeAgent
import com.eggman.backstage.surfaces.memorySettings
import com.eggman.backstage.testutil.FakeDesktopHost
import com.eggman.backstage.ui.AgentScreenActivity
import com.eggman.backstage.ui.chat.DesktopPaneRules
import com.eggman.backstage.ui.desktop.DesktopSettings
import com.eggman.backstage.ui.settings.SettingsStores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * One start screen with a menu and no navigation bar. The Flutter pages live in Dextop's activity, which is not part of
 * the library: it is registered here like the merged app declares it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class DesktopSettingsRobolectricTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val pages get() = ComponentName(app.packageName, SessionNotification.HOME_ACTIVITY)
    private var scenario: ActivityScenario<AgentScreenActivity>? = null

    @Before fun setUp() {
        RoboSupport.resetProcess()
        AgentAccess.override = FakeAgent()
    }

    @After fun tearDown() {
        scenario?.close()
        RoboSupport.resetProcess()
    }

    private fun withPages() = shadowOf(app.packageManager).addActivityIfNotPresent(pages)

    private fun start(target: Target = Target.DESKTOP) {
        SettingsStores.set(memorySettings().apply { onboardingDone = true; defaultTarget = target })
        scenario = ActivityScenario.launch(Intent(app, AgentScreenActivity::class.java))
        compose.waitForIdle()
    }

    private fun menu(label: String) {
        compose.onNodeWithContentDescription("Menu").performClick(); compose.waitForIdle()
        compose.onAllNodesWithText(label).onLast().performClick(); compose.waitForIdle()
    }

    private fun assertOpened(page: ShellPage) {
        val started = startedFromActivity()!!
        assertEquals(pages, started.component)
        assertEquals(page.wireName, started.getStringExtra(ShellPage.EXTRA))
        assertEquals(EntryRouter.trustToken, started.getStringExtra(EntryRouter.EXTRA_TRUST))
        // Same task, brought forward as it is, no transition.
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NO_ANIMATION != 0)
        assertFalse(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    private fun startedFromActivity(): Intent? {
        var started: Intent? = null
        scenario!!.onActivity { a -> started = shadowOf(a).nextStartedActivity }
        return started
    }

    @Test fun theLibraryDeclaresNoLauncher() {
        // The one launcher icon is Dextop's (it leads to the start screen); scripts/lib/verify_apk.py checks the merged APK.
        val launchers = app.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName), 0,
        ).map { it.activityInfo.name }
        assertEquals(emptyList<String>(), launchers)
    }

    @Test fun theDesktopOptionsOpenOnlyWhenTheyArePartOfTheApp() {
        assertFalse(DesktopSettings.available(app))
        assertFalse(DesktopSettings.open(app))
        assertNull(shadowOf(app).nextStartedActivity)

        withPages()
        assertTrue(DesktopSettings.available(app))
        assertTrue(DesktopSettings.open(app))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(pages, started.component)
        assertEquals("desktop", started.getStringExtra(ShellPage.EXTRA))
        assertNull("explicit, never an implicit MAIN/LAUNCHER intent", started.action)
        // Outside an activity (application context) the page needs a task of its own.
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun linuxAndSettingsOpenFromTheMenuAndTheAgentsPagesStayHere() {
        withPages()
        start()
        menu("Task history")
        compose.onNodeWithContentDescription("Refresh").assertExists()
        assertNull(startedFromActivity())
        menu("Linux"); assertOpened(ShellPage.LINUX)
        // A block of settings unfolds in place; its entries open the pages.
        menu("Dextop settings")
        assertNull(startedFromActivity())
        compose.onNodeWithText("Desktop options").performScrollTo().performClick(); compose.waitForIdle()
        assertOpened(ShellPage.DESKTOP)
    }

    @Test fun aDextopCategoryOpensItsSectionOfTheSettings() {
        withPages(); ShellMenu.setDextop(app, listOf(ShellMenu.Entry("mouse", "Mouse and touchpad"))); start()
        menu("Dextop settings")
        compose.onNodeWithText("Mouse and touchpad").performScrollTo().performClick(); compose.waitForIdle()
        val started = startedFromActivity()!!
        assertEquals(ShellPage.SETTINGS.wireName, started.getStringExtra(ShellPage.EXTRA))
        assertEquals("mouse", started.getStringExtra(ShellPage.EXTRA_SECTION))
    }

    @Test fun backOnTheStartScreenLeavesTheAppOpen() {
        withPages()
        start()
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        scenario!!.onActivity { assertFalse(it.isFinishing) }
        assertNull(startedFromActivity())
    }

    @Test fun theStartScreenStartsBothDesktops() {
        withPages()
        val host = FakeDesktopHost(active = false)
        AgentAccess.hostOverride = host
        start()
        compose.onNodeWithContentDescription(DesktopPaneRules.START_MENU).performClick(); compose.waitForIdle()
        compose.onNodeWithText(DesktopPaneRules.START_DEXTOP).performClick(); compose.waitForIdle()
        assertOpened(ShellPage.START_DEXTOP)
        assertFalse(host.active)
        // The button itself starts it in the background, like the first entry of its menu.
        compose.onNodeWithText(DesktopPaneRules.START).performClick(); compose.waitForIdle()
        if (com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION) {
            // Without a privilege manager this build says what is missing instead.
            compose.onNodeWithText("Close").assertExists()
            assertFalse(host.active)
            return
        }
        val until = System.currentTimeMillis() + 5_000 // started off the main thread (SurfaceScope)
        while (!host.active && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("start HIDDEN" in host.calls)
    }

    @Test fun theDesktopCanBeStoppedWhateverTheAgentsTarget() {
        withPages()
        for (target in listOf(Target.DESKTOP, Target.PHONE)) {
            val host = FakeDesktopHost(active = true)
            AgentAccess.hostOverride = host
            start(target)
            compose.onNodeWithContentDescription(DesktopPaneRules.STOP).performClick(); compose.waitForIdle()
            assertTrue("$target", "stop" in host.calls)
            scenario!!.close(); scenario = null
        }
    }

    @Test fun theDesktopsResolutionIsChosenOnTheStartScreen() {
        withPages()
        var selected = "device"
        AgentAccess.hostOverride = object : DesktopHost by FakeDesktopHost(active = false), DesktopHostExtras by NoExtras {
            override fun resolutions() = listOf(DesktopHostExtras.Resolution("device", "Automatic", "2520 × 1080", selected == "device"),
                DesktopHostExtras.Resolution("backstage:INNER_SCREEN", "Inner screen", "2184 × 1968", selected != "device"))
            override fun selectResolution(id: String): Boolean { selected = id; return true }
        }
        start()
        fun shown(text: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        shown("DeX resolution: Automatic")
        compose.onNodeWithText("DeX resolution: Automatic").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Inner screen").performClick(); compose.waitForIdle()
        assertEquals("backstage:INNER_SCREEN", selected)
        shown("DeX resolution: Inner screen")
    }

    private object NoExtras : DesktopHostExtras {
        override fun setMiniStatus(text: String?) = Unit
        override fun setMiniShape(shape: String) = false
        override fun miniShape() = DesktopHostExtras.SHAPE_ROUNDED
        override fun usePrivilegeProvider(provider: String) = false
        override fun desktopAccessibilityComponent(): String? = null
    }
}
