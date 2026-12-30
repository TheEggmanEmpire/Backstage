package com.eggman.backstage.browser

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieTextTest {
    @Test fun headersAreSplitIntoNamesAndValues() {
        assertEquals(listOf("a" to "1", "token" to "x=y==", "" to "flag", "e" to ""), CookieText.parse("a=1; token=x=y==; flag; e="))
        assertEquals(emptyList<Pair<String, String>>(), CookieText.parse(null))
        assertEquals(emptyList<Pair<String, String>>(), CookieText.parse(" ; "))
    }

    @Test fun removalCoversEveryDomainAndPathThatReachesThePage() {
        val all = CookieText.expire("sid", "https://www.shop.example/a/b".toHttpUrl())
        assertTrue(all.all { it.startsWith("sid=; Max-Age=0;") && "; Secure" in it })
        for (domain in listOf("", "; Domain=www.shop.example", "; Domain=shop.example")) for (path in listOf("/", "/a", "/a/", "/a/b"))
            assertTrue("$path$domain", all.any { it.endsWith("; Path=$path$domain") })
        assertTrue(all.none { it.endsWith("Domain=example") })
        assertEquals(1, CookieText.expire("__Host-id", "https://a.b.example/x".toHttpUrl()).size)
        assertTrue(CookieText.expire("x", "http://192.168.1.1/".toHttpUrl()).none { "Domain" in it || "Secure" in it })
    }
}
