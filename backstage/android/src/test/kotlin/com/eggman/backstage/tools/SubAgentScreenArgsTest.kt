package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.SubAgentScreen
import org.junit.Assert.*
import org.junit.Test

class SubAgentScreenArgsTest {
    @Test fun acceptsStringsAndLegacyBooleans() {
        assertEquals(SubAgentScreen.NONE, parseSubAgentScreen(null))
        assertEquals(SubAgentScreen.NONE, parseSubAgentScreen(false))
        assertEquals(SubAgentScreen.NONE, parseSubAgentScreen("none"))
        assertEquals(SubAgentScreen.SHARED, parseSubAgentScreen(true))
        assertEquals(SubAgentScreen.SHARED, parseSubAgentScreen("true"))
        assertEquals(SubAgentScreen.SHARED, parseSubAgentScreen("shared"))
        assertEquals(SubAgentScreen.OWN, parseSubAgentScreen("own"))
    }

    @Test fun rejectsMisspelledMode() {
        assertThrows(IllegalArgumentException::class.java) { parseSubAgentScreen("public") }
    }
}
