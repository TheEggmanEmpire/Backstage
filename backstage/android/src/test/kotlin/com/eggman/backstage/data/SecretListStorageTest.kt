package com.eggman.backstage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretListStorageTest {
    /** Works like the keystore cipher: without its key it hands the text back unencrypted. */
    private class Cipher : SecretCipher {
        var works = true
        override fun encrypt(plain: String) = if (works) "enc1:" + plain.reversed() else plain
        override fun decrypt(stored: String) = if (stored.startsWith("enc1:")) stored.removePrefix("enc1:").reversed() else stored
    }

    private val cipher = Cipher()
    private val prefs = MemoryStore()
    private val settings = Settings(prefs, cipher)
    private val computer = Computer("1", "Mac", "mac.local", "me", password = "topsecret")
    private val server = LocalMcpServer("1", "One", "run", mapOf("TOKEN" to "topsecret"))

    @Test fun listsAreNeverStoredUnencryptedAndTheOldOnesStay() {
        settings.computers = listOf(computer)
        settings.localMcpServers = listOf(server)
        cipher.works = false
        assertThrows(IllegalStateException::class.java) { settings.computers = listOf(computer.copy(password = "another")) }
        assertThrows(IllegalStateException::class.java) { settings.localMcpServers = emptyList() }
        for (key in listOf("computers", "local_mcp")) assertFalse("topsecret" in prefs.getString(key)!! || "another" in prefs.getString(key)!!)
        assertEquals("topsecret", settings.computers.single().password)
        assertEquals(server, settings.localMcpServers.single())
    }

    @Test fun aPlainListIsStillReadAndEncryptedWithTheNextChange() {
        cipher.works = false
        prefs.putString("computers", """[{"id":"1","name":"Mac","host":"mac.local","user":"me","password":"topsecret"}]""")
        assertEquals("topsecret", settings.computers.single().password)
        cipher.works = true
        settings.computers = settings.computers
        assertTrue(prefs.getString("computers")!!.startsWith("enc1:"))
        assertEquals("topsecret", settings.computers.single().password)
    }
}
