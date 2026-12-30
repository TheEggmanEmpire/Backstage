package com.eggman.backstage.media

import com.eggman.backstage.tools.ToolArgumentException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class StreamAddressTest {
    private val lookup: (String) -> List<InetAddress> = { host -> listOf(InetAddress.getByAddress(host, if ("home" in host) byteArrayOf(192.toByte(), 168.toByte(), 1, 5) else byteArrayOf(93, 184.toByte(), 1, 1))) }
    private fun resolve(url: String, redirects: Map<String, String> = emptyMap(), words: List<String>? = null) =
        StreamAddress.resolve(url, words, lookup) { at, _ -> redirects[at.toString()] }

    @Test fun redirectsAreFollowedToTheStream() {
        assertEquals("https://cdn.example.net/b.mp3?x=1", resolve("https://a.example/s", mapOf("https://a.example/s" to "/t", "https://a.example/t" to "https://cdn.example.net/b.mp3?x=1")))
    }

    @Test fun onlyHttpsWithoutCredentials() {
        listOf("http://a.example/x", "file:///data/x", "content://media/1", "not a url", "https://u:p@a.example/").forEach {
            assertThrows(it, ToolArgumentException::class.java) { resolve(it) }
        }
        assertThrows(ToolArgumentException::class.java) { resolve("https://a.example/s", mapOf("https://a.example/s" to "http://a.example/t")) }
    }

    @Test fun privateHostsNeedTheUsersWords() {
        assertThrows(ToolArgumentException::class.java) { resolve("https://home.example/x") }
        assertThrows(ToolArgumentException::class.java) { resolve("https://a.example/s", mapOf("https://a.example/s" to "https://home.example/x")) }
        assertEquals("https://home.example/x", resolve("https://home.example/x", words = listOf("play https://home.example/x")))
    }

    @Test fun endlessRedirectsStop() {
        assertThrows(IOException::class.java) { resolve("https://a.example/s", mapOf("https://a.example/s" to "/s")) }
    }
}
