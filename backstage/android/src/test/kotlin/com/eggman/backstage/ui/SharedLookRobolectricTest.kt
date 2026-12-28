package com.eggman.backstage.ui

import android.content.Context
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.eggman.backstage.entry.EntryRouter.Screen
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.theme.BackstageTheme
import com.eggman.backstage.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The theme, the shell navigation and the page switch that the Compose screens share with the Flutter pages. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class SharedLookRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val preferences get() = RuntimeEnvironment.getApplication()
        .getSharedPreferences(ThemeMode.PREFERENCES, Context.MODE_PRIVATE)

    private fun choose(mode: String) {
        preferences.edit().putString(ThemeMode.KEY, mode).commit()
        compose.waitForIdle()
    }

    @Test fun onlyAnExplicitChoiceOverridesTheSystem() {
        for (system in listOf(true, false)) {
            assertTrue(ThemeMode.isDark("dark", system))
            assertFalse(ThemeMode.isDark("light", system))
            for (mode in listOf(null, "system", "other")) assertEquals(system, ThemeMode.isDark(mode, system))
        }
    }

    @Test fun aVisibleScreenFollowsTheAppsAppearanceSetting() {
        var surface = Color.Unspecified
        compose.setContent { BackstageTheme { surface = MaterialTheme.colorScheme.surface } }
        compose.waitForIdle()
        assertTrue(surface.luminance() > 0.5f)
        choose("dark")
        assertTrue(surface.luminance() < 0.5f)
        choose("light")
        assertTrue(surface.luminance() > 0.5f)
    }

    @Test fun aValueOfAnotherTypeCountsAsNoChoice() {
        preferences.edit().putInt(ThemeMode.KEY, 1).commit()
        assertEquals(null, ThemeMode.read(preferences))
    }

    @Test fun theBottomBarIs80DpHighAndSelectsAgent() {
        val opened = mutableListOf<ShellPage?>()
        compose.setContent { BackstageTheme { Box(Modifier.testTag("bar")) { ShellNavigation(false, 411, null, opened::add) } } }
        compose.onNodeWithTag("bar").assertHeightIsEqualTo(80.dp)
        compose.onNodeWithText("Agent").assertIsSelected().performClick()
        for (label in listOf("Home", "Linux", "Settings")) compose.onNodeWithText(label).assertIsNotSelected().performClick()
        assertEquals(listOf(null, ShellPage.HOME, ShellPage.LINUX, ShellPage.SETTINGS), opened)
    }

    @Test @Config(qualifiers = "w700dp-h900dp") fun aMediumWindowShowsTheLabelsBesideTheIcons() {
        compose.setContent { BackstageTheme { Box(Modifier.testTag("bar")) { ShellNavigation(false, 700, null) {} } } }
        compose.onNodeWithTag("bar").assertHeightIsEqualTo(80.dp)
        compose.onNodeWithText("Agent").assertIsSelected()
    }

    @Test @Config(qualifiers = "w1280dp-h800dp") fun theRailWidensWithTheWindow() {
        var width by mutableIntStateOf(900)
        compose.setContent { BackstageTheme { Box(Modifier.testTag("rail")) { ShellNavigation(true, width, ShellPage.SETTINGS) {} } } }
        compose.onNodeWithTag("rail").assertWidthIsEqualTo(77.dp)
        width = 1200
        compose.waitForIdle()
        compose.onNodeWithTag("rail").assertWidthIsEqualTo(185.dp)
        assertEquals(4, compose.onAllNodes(isSelectable()).fetchSemanticsNodes().size)
    }

    @Test fun theMenuHoldsEveryPageOfTheApp() {
        val chosen = mutableListOf<MenuTarget>()
        compose.setContent { BackstageTheme { AgentMenu(rememberDrawerState(DrawerValue.Open), Screen.CHAT, chosen::add) {} } }
        compose.onNodeWithText("Agent").assertIsSelected()
        for (label in listOf("Home", "Agent", "Task history", "Automate", "Linux", "Settings"))
            compose.onNodeWithText(label).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(MenuTarget.Page(ShellPage.HOME), MenuTarget.Agent(Screen.CHAT), MenuTarget.Agent(Screen.HISTORY),
            MenuTarget.Agent(Screen.SCHEDULES), MenuTarget.Page(ShellPage.LINUX), MenuTarget.Page(ShellPage.SETTINGS)), chosen)
    }
}
