package com.eggman.backstage.ui

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import com.eggman.backstage.entry.EntryRouter.Screen
import com.eggman.backstage.shell.ShellMenu
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.settings.SettingsCatalog
import com.eggman.backstage.ui.settings.SettingsGroup
import com.eggman.backstage.ui.theme.BackstageTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The menu: a pane beside the page in wide windows, a drawer over it in narrow ones, with two blocks of settings. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w860dp-h950dp-xhdpi")
class AgentMenuRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val chosen = mutableListOf<MenuTarget>()
    private var current by mutableStateOf<MenuTarget?>(MenuTarget.Agent(Screen.CHAT))

    @Before fun dextopCategories() = ShellMenu.setDextop(context, listOf(ShellMenu.Entry("display", "Display"), ShellMenu.Entry("mouse", "Mouse")))

    private fun show() = compose.setContent {
        BackstageTheme { AgentMenu(current, { chosen += it; current = it }) { menu -> menu?.invoke(); Text("The page") } }
    }

    private fun isShown(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private fun menuButtons() = compose.onAllNodesWithContentDescription("Menu").fetchSemanticsNodes().size

    @Test fun thePaneStaysOpenWhenAPageIsChosen() {
        show()
        for (label in listOf("Task history", "Automate", "Linux", "Home")) {
            compose.onNodeWithText(label).performClick()
            compose.onNodeWithText(label).assertIsDisplayed().assertIsSelected()
        }
        assertEquals(listOf(MenuTarget.Agent(Screen.HISTORY), MenuTarget.Agent(Screen.SCHEDULES), MenuTarget.Page(ShellPage.LINUX), MenuTarget.Agent(Screen.CHAT)), chosen)
        compose.onNodeWithText("The page").assertIsDisplayed()
    }

    @Test fun theButtonTogglesThePaneAndTheChoiceIsStored() {
        show()
        assertTrue(ShellMenu.isOpen(context, ShellMenu.KEY_PANE_OPEN))
        compose.onNodeWithContentDescription("Menu").performClick()
        assertFalse(isShown("Task history"))
        assertFalse(ShellMenu.isOpen(context, ShellMenu.KEY_PANE_OPEN))
        // The page's own title row has the button.
        assertEquals(1, menuButtons())
        compose.onNodeWithContentDescription("Menu").performClick()
        assertTrue(isShown("Task history"))
        assertTrue(ShellMenu.isOpen(context, ShellMenu.KEY_PANE_OPEN))
    }

    @Test fun aChangeFromTheOtherSideOfTheAppIsFollowed() {
        show()
        assertTrue(isShown("Task history"))
        compose.runOnIdle { ShellMenu.setOpen(context, ShellMenu.KEY_PANE_OPEN, false) }
        compose.waitForIdle()
        assertFalse(isShown("Task history"))
    }

    @Test fun aBlockHeaderOnlyFoldsAndUnfolds() {
        show()
        assertFalse(isShown(SettingsGroup.MODEL.title))
        compose.onNodeWithText("Backstage settings").performClick()
        assertTrue(isShown(SettingsGroup.MODEL.title))
        assertFalse(isShown("Desktop options"))
        assertTrue(ShellMenu.isOpen(context, ShellMenu.KEY_BACKSTAGE_OPEN))
        compose.onNodeWithText("Backstage settings").performClick()
        assertFalse(isShown(SettingsGroup.MODEL.title))
        assertTrue(chosen.isEmpty())
    }

    @Test fun theBackstageBlockHoldsEveryGroupInTheOrderOfSettings() {
        show()
        compose.onNodeWithText("Backstage settings").performClick()
        val groups = SettingsCatalog.groups(context).mapNotNull { SettingsGroup.parse(it["id"]) }
        assertTrue(groups.size > 8)
        for (group in groups) compose.onNodeWithText(group.title).performScrollTo().performClick()
        assertEquals(groups.map { MenuTarget.Agent(Screen.SETTINGS, it) }, chosen)
    }

    @Test fun theDextopBlockOpensItsCategories() {
        show()
        compose.onNodeWithText("Dextop settings").performScrollTo().performClick()
        for (label in listOf("Desktop options", "Display", "Mouse")) compose.onNodeWithText(label).performScrollTo().performClick()
        assertEquals(listOf(MenuTarget.Page(ShellPage.DESKTOP), MenuTarget.Page(ShellPage.SETTINGS, "display"), MenuTarget.Page(ShellPage.SETTINGS, "mouse")), chosen)
    }

    @Test fun theBlockOfTheOpenPageIsUnfoldedAndItsEntrySelected() {
        current = MenuTarget.Agent(Screen.SETTINGS, SettingsGroup.SAFETY)
        show()
        compose.onNodeWithText(SettingsGroup.SAFETY.title).assertIsSelected()
        assertFalse(isShown("Desktop options"))
        compose.runOnIdle { current = MenuTarget.of(Screen.LICENSES, SettingsGroup.MODEL) }
        compose.waitForIdle()
        assertTrue(isShown("Desktop options"))
        assertEquals(MenuTarget.Page(ShellPage.SETTINGS, "about"), current)
        assertEquals(MenuTarget.Agent(Screen.SETTINGS, SettingsGroup.INSTRUCTIONS), MenuTarget.of(Screen.SKILLS, SettingsGroup.MODEL))
    }

    @Test @Config(qualifiers = "w411dp-h891dp-xxhdpi") fun inANarrowWindowTheDrawerClosesAfterAChoiceAndOnBack() {
        show()
        fun drawerOpen() = compose.onNodeWithText("Task history").let { runCatching { it.assertIsDisplayed() }.isSuccess }
        assertFalse(drawerOpen())
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.waitForIdle()
        assertTrue(drawerOpen())
        compose.onNodeWithText("Task history").performClick()
        compose.waitForIdle()
        assertFalse(drawerOpen())
        assertEquals(listOf<MenuTarget>(MenuTarget.Agent(Screen.HISTORY)), chosen)
        // The drawer leaves the stored choice for wide windows alone.
        assertTrue(ShellMenu.isOpen(context, ShellMenu.KEY_PANE_OPEN))
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.waitForIdle()
        assertTrue(drawerOpen())
        Espresso.pressBack()
        compose.waitForIdle()
        assertFalse(drawerOpen())
    }
}
