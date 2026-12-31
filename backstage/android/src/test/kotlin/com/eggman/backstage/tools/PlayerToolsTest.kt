package com.eggman.backstage.tools

import com.eggman.backstage.files.AgentFiles
import com.eggman.backstage.media.MediaAction
import com.eggman.backstage.media.MediaItem
import com.eggman.backstage.media.NowPlaying
import com.eggman.backstage.media.OtherPlayers
import com.eggman.backstage.media.OwnPlayer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class PlayerToolsTest {
    @get:Rule val folder = TemporaryFolder()

    private class Own : OwnPlayer {
        var state: NowPlaying? = null
        var address = ""
        override suspend fun now() = state
        override suspend fun play(address: String, title: String): NowPlaying {
            if ("broken" in address) throw IOException("This file or stream cannot be played.")
            this.address = address
            return NowPlaying(title, true, 0, 60_000).also { state = it }
        }
        override suspend fun pause() { state = state?.copy(playing = false) }
        override suspend fun resume() { state = state?.copy(playing = true) }
        override suspend fun seek(positionMs: Long) { state = state?.copy(positionMs = positionMs) }
        override suspend fun stop() { state = null }
    }

    private class Others(var players: List<NowPlaying>?) : OtherPlayers {
        val calls = ArrayList<String>()
        override fun list() = players
        override fun act(app: String?, action: MediaAction, positionMs: Long) =
            (app == null || players!!.any { it.app == app }).also { if (it) calls += "act $app $action $positionMs" }
        override fun press(action: MediaAction) = true.also { calls += "press $action" }
    }

    private val own = Own()
    private val others = Others(null)
    private val library = FakePhotoLibrary()
    private val files by lazy { AgentFiles(folder.root, null) }
    private val tools by lazy {
        ToolRegistry(listOf(MediaPlayTool({ own }, { library }, { files }, { url, _ -> if ("private" in url) throw ToolArgumentException("Refused") else url }),
            MediaControlTool({ own }, { others })))
    }
    private fun run(name: String, args: String) = runBlocking { tools.execute(TestToolContext(), name, JSONObject(args)) }

    @Test fun playsFilesVideosAndStreams() {
        files.save("a b #1.mp3", "x".byteInputStream())
        assertTrue(run("media_play", """{"name":"a b #1.mp3"}""").text.contains("“a b #1.mp3” (1:00)"))
        assertTrue(own.address, own.address.startsWith("file:") && own.address.endsWith("a%20b%20%231.mp3"))
        library.items += MediaItem(4, true, "v.mp4", "Camera", 0, 0, 0, 1, 1)
        library.items += MediaItem(5, false, "p.jpg", "Camera", 0, 0, 0, 1, 1)
        assertFalse(run("media_play", """{"id":4}""").isError)
        assertEquals("content://media/4", own.address)
        assertTrue(run("media_play", """{"id":5}""").text.contains("photo_view"))
        assertTrue(run("media_play", """{"url":"https://radio.example/live?token=abc"}""").text.contains("“radio.example/live”"))
    }

    @Test fun badSourcesAreRefused() {
        listOf("{}", """{"name":"x.mp3"}""", """{"name":"a","url":"https://a.example"}""", """{"id":"abc"}""", """{"id":9}""",
            """{"url":"https://private.example"}""", """{"url":"https://a.example/broken"}""").forEach { assertTrue(it, run("media_play", it).isError) }
        library.allowed = false
        assertTrue(run("media_play", """{"id":4}""").isError)
        assertEquals("", own.address)
    }

    @Test fun controlsTheOwnSound() {
        own.state = NowPlaying("Song", true, 0, 60_000)
        assertEquals("paused “Song” at 0:00 of 1:00", run("media_control", """{"action":"pause"}""").text)
        assertEquals("paused “Song” at 0:30 of 1:00", run("media_control", """{"action":"seek","seconds":30}""").text)
        assertTrue(run("media_control", """{"action":"seek","seconds":61}""").isError)
        assertTrue(run("media_control", """{"action":"seek"}""").isError)
        assertTrue(run("media_control", """{"action":"next"}""").isError)
        assertEquals("Stopped “Song”.", run("media_control", """{"action":"stop"}""").text)
        assertTrue(run("media_control", """{"action":"pause","player":"own"}""").isError)
        assertTrue(others.calls.isEmpty())
    }

    @Test fun otherAppsAreReachedByMediaKeyWithoutNotificationAccess() {
        assertFalse(run("media_control", """{"action":"next"}""").isError)
        assertEquals(listOf("press NEXT"), others.calls)
        assertTrue(run("media_control", """{"action":"seek","seconds":3}""").text.contains("Notification access"))
        assertTrue(run("media_control", """{"action":"pause","app":"Radio"}""").isError)
    }

    @Test fun otherAppsAreReachedByTheirSession() {
        others.players = listOf(NowPlaying("Line\none", true, 5_000, 0, "Radio", "DJ"))
        assertTrue(run("media_control", """{"action":"status"}""").text.contains("Radio: playing “Line one” by DJ at 0:05"))
        own.state = NowPlaying("Song", true, 0, 0)
        assertFalse(run("media_control", """{"action":"pause","app":"Radio"}""").isError)
        assertFalse(run("media_control", """{"action":"seek","seconds":2.5,"player":"other"}""").isError)
        assertEquals(listOf("act Radio PAUSE 0", "act null SEEK 2500"), others.calls)
        assertTrue(run("media_control", """{"action":"pause","app":"Nope"}""").text.contains("Open players: Radio"))
        others.players = emptyList()
        assertTrue(run("media_control", """{"action":"pause","player":"other"}""").isError)
        assertTrue(run("media_control", """{"action":"explode"}""").isError)
    }

    @Test fun withoutAnOwnPlayerOnlyOtherAppsAreControlled() {
        others.players = listOf(NowPlaying("Line one", true, 0, 60_000, app = "Radio"))
        val tool = MediaControlTool(null, { others })
        assertFalse("media_play" in tool.description + tool.schema)
        assertFalse(tool.schema.getJSONObject("properties").has("player"))
        val only = ToolRegistry(listOf(tool))
        fun control(args: String) = runBlocking { only.execute(TestToolContext(), "media_control", JSONObject(args)) }
        assertFalse(control("""{"action":"pause"}""").isError)
        assertEquals(listOf("act null PAUSE 0"), others.calls)
        assertTrue(control("""{"action":"status"}""").text.contains("Radio: playing"))
    }
}
