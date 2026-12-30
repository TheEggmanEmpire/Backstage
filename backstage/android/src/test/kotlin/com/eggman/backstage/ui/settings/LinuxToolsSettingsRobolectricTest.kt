package com.eggman.backstage.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.eggman.backstage.data.MemoryStore
import com.eggman.backstage.data.Settings
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LinuxToolsSettingsRobolectricTest {
    @get:Rule val compose = createComposeRule()
    private val settings = Settings(MemoryStore())
    private val before = LinuxHosts.current

    @After fun restore() { LinuxHosts.current = before }

    private fun show(host: LinuxHost?) {
        LinuxHosts.current = host
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { LinuxToolsSection(CoreSettingsStore(settings)) } } }
    }

    private fun host(vararg containers: LinuxHost.Container) = object : LinuxHost {
        override val privileged = false
        override suspend fun containers() = containers.toList()
        override suspend fun run(containerId: String, script: String, timeoutSeconds: Int) = error("not used")
    }

    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun choosesApprovalAndContainer() {
        show(host(LinuxHost.Container("a", "Debian", "debian", true), LinuxHost.Container("b", "Ubuntu", "ubuntu", true), LinuxHost.Container("c", "Arch", "arch", false)))
        waitFor("Ubuntu")
        assertTrue(compose.onAllNodesWithText("Arch").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Ubuntu").performScrollTo().performClick()
        compose.onNodeWithText("Auto").performScrollTo().performClick()
        waitFor("without asking.")
        assertEquals("b", settings.linuxContainer)
        assertTrue(settings.linuxAutoApprove)
        waitFor("Automatic")
        compose.onNodeWithText("Automatic").performScrollTo().performClick()
        assertEquals("", settings.linuxContainer)
    }

    @Test fun switchingOffHidesTheRest() {
        show(host())
        waitFor("No Linux is installed yet")
        compose.onAllNodes(isToggleable()).onFirst().performClick()
        compose.waitForIdle()
        assertFalse(settings.linuxTools)
        assertTrue(compose.onAllNodesWithText("Phone commands in Linux").fetchSemanticsNodes().isEmpty())
    }

    @Test fun saysWhenThereIsNoLinux() {
        show(null)
        waitFor("Linux is not part of this build")
    }
}
