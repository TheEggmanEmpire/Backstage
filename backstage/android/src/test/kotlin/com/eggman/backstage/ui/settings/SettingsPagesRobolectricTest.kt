package com.eggman.backstage.ui.settings

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.llm.ModelListResult
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsPagesRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private var previousHost: com.eggman.backstage.host.DesktopHost? = null
    @Before fun isolateHost() { previousHost = DesktopHosts.current; DesktopHosts.current = null }
    @After fun restoreHost() { DesktopHosts.current = previousHost }

    private val settings = Settings(MemoryStore()).apply { provider = com.eggman.backstage.data.Provider.ANTHROPIC }
    private val store = object : BackstageSettingsStore by CoreSettingsStore(settings) {
        override suspend fun fetchModels(providerId: String, force: Boolean): ModelListResult =
            ModelListResult.Unavailable("Offline test")
        override suspend fun detectContext(providerId: String) = Unit
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private fun open(group: SettingsGroup, tools: Boolean = false, onBack: () -> Unit = {}, onSkills: () -> Unit = {}) =
        compose.setContent { SettingsScreen(store, group, onBack, {}, onOpenSkills = onSkills, revealMcpTools = tools) }

    @Test fun aGroupIsOnePageWithAWayBack() {
        var back = 0
        open(SettingsGroup.MODEL, onBack = { back++ })
        compose.onNodeWithText("Model & provider").assertExists()
        compose.onNodeWithText("Instructions").assertDoesNotExist()
        compose.onNodeWithText("API key").performScrollTo().performTextInput("unit-test-key")
        compose.runOnIdle { assertEquals("unit-test-key", settings.apiKey()) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals(1, back) }
    }

    @Test fun switchesKeepTheirBinding() {
        open(SettingsGroup.AGENT)
        val before = settings.planMode
        compose.onAllNodes(isToggleable())[0].performScrollTo().performClick()
        compose.runOnIdle { assertEquals(!before, settings.planMode) }
    }

    @Test fun aSectionDoesNotRepeatThePagesTitle() {
        open(SettingsGroup.VOICE)
        assertEquals(1, compose.onAllNodesWithText("Voice").fetchSemanticsNodes().size)
    }

    @Test fun aToolResultOpensTheToolList() {
        open(SettingsGroup.CONNECTIONS, tools = true)
        compose.onNodeWithText("Hide experimental tools").assertExists()
        compose.onNodeWithText("tap_screen").performScrollTo().assertExists()
    }

    @Test fun theListOffersWhatThisDeviceHas() {
        fun ids() = SettingsCatalog.groups(app).map { it.getValue("id") }
        assertTrue(ids().containsAll(listOf("MODEL", "SAFETY", "VOICE", "ABOUT")))
        assertFalse("DESKTOP" in ids())
        assertTrue(SettingsCatalog.search(app, "picture in picture").none { it["group"] == "DESKTOP" })
        DesktopHosts.current = com.eggman.backstage.testutil.FakeDesktopHost()
        assertTrue("DESKTOP" in ids())
        assertTrue(SettingsCatalog.search(app, "picture in picture").any { it["group"] == "DESKTOP" })
    }

    @Test fun searchNamesThePageOfEachSetting() {
        assertEquals("MODEL", SettingsCatalog.search(app, "credential").first { it["title"] == "API key" }["group"])
        assertEquals("skills", SettingsCatalog.search(app, "plugins").first { it["title"] == "Skills" }["screen"])
        val tool = SettingsCatalog.search(app, "tap_screen").first { it["title"] == "tap_screen" }
        assertEquals("CONNECTIONS" to "true", tool["group"] to tool["tools"])
        assertTrue(SettingsCatalog.search(app, "zzzzzzzz").isEmpty())
        assertTrue(SettingsCatalog.search(app, " ").isEmpty())
    }
}
