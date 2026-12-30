package com.eggman.backstage.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectedButtonsTest {
    @Test fun buttonsWrapOnlyWhenTheLineIsFull() {
        assertEquals(emptyList<Int>(), lineStarts(emptyList(), 100, 2))
        assertEquals(listOf(0), lineStarts(listOf(40, 58), 100, 2))
        assertEquals(listOf(0, 1), lineStarts(listOf(40, 59), 100, 2))
        assertEquals(listOf(0, 2, 3), lineStarts(listOf(50, 48, 90, 30), 100, 2))
    }

    @Test fun aButtonWiderThanTheLineStandsAlone() {
        assertEquals(listOf(0, 1, 2), lineStarts(listOf(300, 20, 300), 100, 2))
    }
}
