package com.eggman.backstage.browser

import com.eggman.backstage.tools.ToolArgumentException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class BrowserPolicyTest {
    private var time = 0L
    private val names = mutableMapOf("site.example" to "93.184.216.34", "cdn.example" to "93.184.216.35", "router.lan" to "192.168.1.1", "zero.example" to "0.0.0.0")
    private var lookups = 0
    private val policy = BrowserPolicy(ownPort = { 8765 }, now = { time }, resolve = { host ->
        lookups++
        val known = names[host] ?: host.trim('[', ']').takeIf { it.matches(Regex("[0-9.]+|[0-9a-f:]+")) } ?: if (host == "localhost") "127.0.0.1" else throw UnknownHostException(host)
        listOf(InetAddress.getByName(known))
    })

    @Test fun onlyWebAddressesAreParsed() {
        assertEquals("https://site.example/", BrowserPolicy.parse(" site.example ").toString())
        assertEquals("https://localhost:3000/a", BrowserPolicy.parse("localhost:3000/a").toString())
        assertEquals("http://site.example/?q=a%20b", BrowserPolicy.parse("HTTP://site.example/?q=a%20b").toString())
        for (bad in listOf("javascript:alert(1)", "file:///sdcard/x", "content://media/1", "intent://x#Intent;end", "data:text/html,x", "about:blank",
            "ftp://site.example", "https://", "", "https://user:pw@site.example/", "https://site.example/a b", "https://site.example/\nx", "https://x.example/" + "a".repeat(5_000)))
            assertThrows(bad, ToolArgumentException::class.java) { BrowserPolicy.parse(bad) }
    }

    @Test fun localAddressesNeedTheUsersOwnWords() {
        assertNull(policy.pageProblem("https://site.example/", emptySet()))
        for (url in listOf("http://router.lan/", "http://127.0.0.1/", "http://localhost/", "http://10.0.0.8/", "http://169.254.1.1/", "http://[::1]/", "http://[fd00::1]/", "http://2130706433/"))
            assertNotNull(url, policy.pageProblem(url, emptySet()))
        assertNull(policy.pageProblem("http://router.lan/admin", setOf("router.lan")))
        assertEquals(setOf("router.lan"), BrowserPolicy.named("router.lan", listOf("open router.lan please")))
        assertEquals(emptySet<String>(), BrowserPolicy.named("router.lan", listOf("open myrouter.lan please")))
        assertEquals(emptySet<String>(), BrowserPolicy.named("router.lan", null))
        assertNotNull(policy.pageProblem("http://zero.example/", setOf("zero.example")))
        assertNotNull(policy.pageProblem("https://missing.example/", emptySet()))
    }

    @Test fun theAppsOwnServerIsNeverOpened() {
        assertNull(policy.pageProblem("http://localhost:3000/", setOf("localhost")))
        assertNotNull(policy.pageProblem("http://localhost:8765/", setOf("localhost")))
        assertFalse(policy.mayLoad("http://localhost:8765/mcp", "localhost", setOf("localhost")))
        assertNull("the same port elsewhere is another server", policy.pageProblem("http://site.example:8765/", emptySet()))
    }

    @Test fun pagesReachPrivateHostsOnlyWhenTheyAreThatHost() {
        assertTrue(policy.mayLoad("https://cdn.example/a.js", "site.example", emptySet()))
        assertFalse(policy.mayLoad("http://router.lan/reboot", "site.example", setOf("router.lan")))
        assertFalse(policy.mayLoad("http://127.0.0.1:5000/", "site.example", emptySet()))
        assertTrue(policy.mayLoad("http://router.lan/style.css", "router.lan", setOf("router.lan")))
        assertTrue(policy.mayLoad("data:image/png;base64,AA", "site.example", emptySet()))
        assertTrue(policy.mayLoad("blob:https://site.example/1", "site.example", emptySet()))
        for (bad in listOf("file:///data/data/x", "content://x/1", "https://missing.example/x", "intent:x")) assertFalse(bad, policy.mayLoad(bad, "site.example", emptySet()))
    }

    @Test fun aHostThatChangesItsAddressIsLookedUpAgain() {
        assertFalse(policy.knownPublic("https://site.example/"))
        assertNull(policy.pageProblem("https://site.example/", emptySet()))
        assertTrue(policy.knownPublic("https://site.example/other"))
        policy.pageProblem("https://site.example/2", emptySet())
        assertEquals(1, lookups)
        names["site.example"] = "192.168.1.1"
        time += 60_000
        assertFalse(policy.knownPublic("https://site.example/"))
        assertNotNull(policy.pageProblem("https://site.example/", emptySet()))
        assertFalse(policy.knownPublic("https://site.example/"))
    }

    @Test fun aPublicAnswerCountsOnlyForAMoment() {
        assertTrue(policy.mayLoad("https://cdn.example/a.js", "site.example", emptySet()))
        names["cdn.example"] = "10.0.0.1"
        time += 3_000
        assertFalse(policy.mayLoad("https://cdn.example/b.js", "site.example", emptySet()))
    }

    @Test fun aHostWithAPrivateAddressStaysPrivate() {
        assertFalse(policy.mayLoad("http://router.lan/", "site.example", emptySet()))
        names["router.lan"] = "93.184.216.34"
        // Many other hosts do not push it out of memory.
        repeat(2_100) { names["h$it.example"] = "93.184.216.34"; policy.mayLoad("https://h$it.example/", "site.example", emptySet()) }
        time += 20 * 60_000
        assertNotNull(policy.pageProblem("http://router.lan/", emptySet()))
        time += 20 * 60_000
        assertNull(policy.pageProblem("http://router.lan/", emptySet()))
    }

    @Test fun aHostThatCannotBeLookedUpIsRefused() {
        policy.pageProblem("https://site.example/", emptySet())
        names.remove("site.example")
        time += 3_000
        assertFalse(policy.mayLoad("https://site.example/a", "site.example", emptySet()))
    }
}
