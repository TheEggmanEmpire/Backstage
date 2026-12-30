package com.eggman.backstage.browser

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class WebsiteStorageTest {
    private val stored = mutableSetOf("https://a.example/", "https://a.example:8443/", "http://new.example/", "file:///")
    private val deleted = mutableListOf<String>()

    @Test fun clearingEndsWhenAndroidListsNothingAnyMore() = runTest {
        var asked = 0
        // A deletion takes effect only after a few more questions.
        WebsiteStorage({ answer -> if (++asked == 3) stored.removeAll { it.startsWith("http") }; answer(stored.toList()) }, deleted::add)
            .clear(listOf("old.example", "https://a.example:8443"))
        assertEquals(3, asked)
        assertEquals(setOf("file:///"), stored)
        for (origin in listOf("https://old.example", "http://old.example", "https://a.example:8443", "http://new.example/")) assertTrue(origin, origin in deleted)
        assertTrue("the app's own page is left alone", "file:///" !in deleted)
    }

    @Test fun dataThatStaysIsAnError() = runTest {
        val storage = WebsiteStorage({ it(stored.toList()) }, deleted::add)
        try { storage.clear(emptyList()); fail() } catch (_: IOException) { }
    }
}
