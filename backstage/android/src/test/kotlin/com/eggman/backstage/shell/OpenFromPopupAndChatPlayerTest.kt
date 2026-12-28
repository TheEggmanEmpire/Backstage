package com.eggman.backstage.shell

import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.host.DesktopHost.Presentation
import com.eggman.backstage.surfaces.memorySettings
import com.eggman.backstage.ui.chat.DesktopPaneRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Open Backstage" from the popup keeps the desktop in the background; the chat's own live player. */
class OpenFromPopupAndChatPlayerTest {
    @Test fun openingFromThePopupKeepsTheDesktopInTheBackground() {
        // The chat's player takes it while it shows; opening the app itself moves nothing.
        assertEquals(ShellPresence.Decision.Nothing, ShellPresence.onAppVisible(Presentation.HIDDEN, false, true))
        assertEquals(ShellPresence.Decision.Nothing, ShellPresence.onAppVisible(Presentation.MINI, false, true))
        // Opened with the popup's button: it stays (or goes) in the background, nothing is started.
        assertEquals(ShellPresence.Decision.Nothing, ShellPresence.onAppVisible(Presentation.HIDDEN, true, true, keepBackground = true))
        assertEquals(ShellPresence.Decision.Present(Presentation.HIDDEN), ShellPresence.onAppVisible(Presentation.MINI, true, true, keepBackground = true))
        assertEquals(ShellPresence.Decision.Nothing, ShellPresence.onAppVisible(Presentation.NONE, true, true, keepBackground = true))
        // Leaving the app afterwards follows the normal pop-out rule.
        assertEquals(ShellPresence.Decision.Present(Presentation.MINI), ShellPresence.onAppLeft(Presentation.HIDDEN, popOut = true))
        assertEquals(ShellPresence.Decision.Nothing, ShellPresence.onAppLeft(Presentation.HIDDEN, popOut = false))
    }

    @Test fun theDesktopPlaysInTheChatOnlyForDesktopTasks() {
        assertTrue(DesktopPaneRules.playsHere(Target.DESKTOP, hostPresent = true))
        assertTrue(DesktopPaneRules.playsHere(Target.AUTO, hostPresent = true))
        assertFalse(DesktopPaneRules.playsHere(Target.PHONE, hostPresent = true))
        assertFalse(DesktopPaneRules.playsHere(Target.DESKTOP, hostPresent = false))
        assertEquals(DesktopPaneRules.Content.PLAYER, DesktopPaneRules.content(Presentation.IN_APP))
        // no "Show desktop here" placeholder; elsewhere it is a status line while the chat takes it.
        assertEquals(DesktopPaneRules.Content.STATUS, DesktopPaneRules.content(Presentation.HIDDEN))
        assertEquals(DesktopPaneRules.Content.STATUS, DesktopPaneRules.content(Presentation.MINI))
        assertEquals(DesktopPaneRules.Content.START, DesktopPaneRules.content(Presentation.NONE))
    }

    @Test fun theCollapsedStateIsRemembered() {
        val settings = memorySettings()
        assertEquals(0, DesktopPaneRules.maxHeightDp(640, keyboardDp = 300))
        assertTrue(DesktopPaneRules.maxHeightDp(900, 0, compact = true) < DesktopPaneRules.maxHeightDp(900, 0))
        assertTrue(DesktopPaneRules.maxHeightDp(900, keyboardDp = 340) < DesktopPaneRules.maxHeightDp(900, keyboardDp = 0))
        assertFalse(settings.agentDesktopCollapsed)
        settings.agentDesktopCollapsed = true
        assertTrue(settings.agentDesktopCollapsed)
        assertFalse(settings.appScreensCollapsed)
        settings.appScreensCollapsed = true
        assertTrue(settings.appScreensCollapsed)
    }
}
