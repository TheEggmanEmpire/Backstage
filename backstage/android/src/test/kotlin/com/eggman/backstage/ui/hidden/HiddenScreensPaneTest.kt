package com.eggman.backstage.ui.hidden

import com.eggman.backstage.host.HiddenScreenHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenScreensPaneTest {
    private val mine = HiddenScreenCard("user-1", "Reddit", 1080, 2400)

    @Test fun thePaneShowsForTheHiddenChipAndWhileAScreenIsOpen() {
        assertTrue(HiddenScreensPaneRules.visible(true, emptyList()))
        assertTrue(HiddenScreensPaneRules.visible(false, listOf(mine)))
        assertFalse(HiddenScreensPaneRules.visible(false, emptyList()))
    }

    @Test fun subagentScreensStayInTheirOwnCard() {
        assertTrue(HiddenScreensPaneRules.listed(HiddenScreenHost.MAIN_OWNER))
        assertTrue(HiddenScreensPaneRules.listed("user-3"))
        assertFalse(HiddenScreensPaneRules.listed("agent-7"))
        assertEquals("Reddit", mine.title)
        assertEquals("Agent · Reddit", mine.copy(agentWorking = true).title)
        assertEquals("Agent · no app open", HiddenScreenCard(HiddenScreenHost.MAIN_OWNER, null, 1, 1).title)
    }

    @Test fun anotherScreenCanOpenUntilTheLimit() {
        assertTrue(HiddenScreensPaneRules.canAdd(HiddenScreenHost.MAX_SCREENS - 1, null))
        assertFalse(HiddenScreensPaneRules.canAdd(HiddenScreenHost.MAX_SCREENS, null))
        assertFalse(HiddenScreensPaneRules.canAdd(0, "Unlock the phone to use a per-app screen."))
    }

    @Test fun picturesMakeWayForTheConversationWhenRoomIsShort() {
        assertTrue(HiddenScreensPaneRules.pictures(800, typing = false))
        assertFalse(HiddenScreensPaneRules.pictures(360, typing = false))
        assertFalse(HiddenScreensPaneRules.pictures(800, typing = true))
    }
}
