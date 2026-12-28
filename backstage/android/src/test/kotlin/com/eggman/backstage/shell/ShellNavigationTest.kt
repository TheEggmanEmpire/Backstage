package com.eggman.backstage.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShellNavigationTest {
    @Test fun onlyKnownPagesCanSelectAFlutterDestination() {
        assertEquals(listOf("desktop", "start", "linux", "settings"), ShellPage.entries.map { it.wireName })
        for (page in ShellPage.entries) assertEquals(page, ShellPage.parse(page.wireName))
        for (value in listOf(null, "", "ai", "home", "Desktop", " settings", "unknown")) assertNull(ShellPage.parse(value))
    }
}
