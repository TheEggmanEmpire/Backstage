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
        assertEquals("Agent · no app open", HiddenScreenCard(HiddenScreenHost.MAIN_OWNER, null, 1, 1).title)
    }

    @Test fun anotherScreenCanOpenUntilTheLimit() {
        assertTrue(HiddenScreensPaneRules.canAdd(HiddenScreenHost.MAX_SCREENS - 1, null))
        assertFalse(HiddenScreensPaneRules.canAdd(HiddenScreenHost.MAX_SCREENS, null))
        assertFalse(HiddenScreensPaneRules.canAdd(0, "Unlock the phone to use a hidden screen."))
    }

    @Test fun picturesMakeWayForTheConversationWhenRoomIsShort() {
        assertTrue(HiddenScreensPaneRules.pictures(800))
        assertFalse(HiddenScreensPaneRules.pictures(360))
    }

    @Test fun aPopupStaysOnTheScreenAndKeepsAUsableSize() {
        val first = PopupBox.initial(1080, 2300, 1080, 2400, bar = 100, index = 0)
        val second = PopupBox.initial(1080, 2300, 1080, 2400, bar = 100, index = 1)
        assertTrue(first.x >= 0 && first.x + first.width <= 1080 && first.y + first.height <= 2300)
        assertTrue(second.x < first.x && second.y > first.y)
        assertEquals(PopupBox(0, 0, 500, 600), PopupBox(-40, -9, 10, 10).within(1080, 2300, 500, 100))
        assertEquals(PopupBox(0, 0, 1080, 2300), PopupBox(50, 50, 9000, 9000).within(1080, 2300, 500, 100))
    }
}
