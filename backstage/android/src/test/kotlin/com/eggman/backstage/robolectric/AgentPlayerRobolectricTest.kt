package com.eggman.backstage.robolectric

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Looper
import com.eggman.backstage.media.AgentPlayer
import com.eggman.backstage.media.MediaPlaybackService
import com.eggman.backstage.media.NowPlaying
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.time.Duration

/** The player and its foreground service. */
@RunWith(RobolectricTestRunner::class)
class AgentPlayerRobolectricTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val address = "content://media/external/video/media/4"
    private val scope = CoroutineScope(Dispatchers.Main)
    private lateinit var player: AgentPlayer
    private var sound = true

    @Before fun setUp() {
        AgentPlayer::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(app, Uri.parse(address)), ShadowMediaPlayer.MediaInfo(60_000, 5))
        player = AgentPlayer.of(app)
        player.hasSound = { sound }
    }

    @After fun tearDown() = player.stopNow()

    private fun <T> main(block: suspend () -> T): Deferred<T> = scope.async { block() }.also { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
    private fun play(): NowPlaying = main { player.play(address, "Clip") }.getCompleted()
    private fun service(): ServiceController<MediaPlaybackService> =
        Robolectric.buildService(MediaPlaybackService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
    private fun titles(n: Notification) = n.actions.map { it.title.toString() }

    @Test fun playsWithANotificationThatPausesAndStops() {
        assertEquals(NowPlaying("Clip", true, 0, 60_000), play())
        val service = service()
        val shadow = shadowOf(service.get())
        assertEquals(listOf("Pause", "Stop"), titles(shadow.lastForegroundNotification))
        service.withIntent(Intent(AgentPlayer.ACTION_PAUSE)).startCommand(0, 2)
        assertEquals(listOf("Play", "Stop"), titles(shadow.lastForegroundNotification))
        service.withIntent(Intent(AgentPlayer.ACTION_STOP)).startCommand(0, 3)
        assertTrue(shadow.isStoppedBySelf)
        assertNull(main { player.now() }.getCompleted())
    }

    @Test fun aFileWithoutSoundStartsNothing() {
        sound = false
        val r = main { runCatching { player.play(address, "Clip") } }.getCompleted()
        assertTrue(r.exceptionOrNull()!!.message!!.contains("no sound"))
        assertNull(main { player.now() }.getCompleted())
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun aServiceWithNothingToPlayShowsItsNotificationAndEnds() {
        val service = Robolectric.buildService(MediaPlaybackService::class.java, Intent(app, MediaPlaybackService::class.java)).create().startCommand(0, 1)
        // Showing the notification creates its channel; Android ends the app when a started service never shows one.
        assertNotNull(app.getSystemService(NotificationManager::class.java).getNotificationChannel(AgentPlayer.CHANNEL))
        assertTrue(shadowOf(service.get()).isForegroundStopped)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
    }

    private val second = "content://media/external/video/media/5"
    private fun addSecond(prepareMs: Int = 5) =
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(app, Uri.parse(second)), ShadowMediaPlayer.MediaInfo(60_000, prepareMs))
    /** The players made during a test, in their order. */
    private fun players(): List<MediaPlayer> {
        val made = ArrayList<MediaPlayer>()
        ShadowMediaPlayer.setCreateListener { player, _ -> made += player }
        return made
    }
    private fun ended(player: MediaPlayer) = shadowOf(player).state == ShadowMediaPlayer.State.END

    @Test fun aLaterSoundReplacesOneThatIsStillBeingPrepared() {
        addSecond()
        val made = players()
        val first = scope.async { runCatching { player.play(address, "First") } }
        val next = scope.async { runCatching { player.play(second, "Second") } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(first.getCompleted().isFailure)
        assertTrue(next.getCompleted().isSuccess)
        assertEquals("Second", main { player.now() }.getCompleted()!!.title)
        assertEquals(listOf(true, false), made.map(::ended))
        player.stopNow()
        assertEquals(listOf(true, true), made.map(::ended))
    }

    @Test fun stoppingEndsASoundThatIsStillBeingPrepared() {
        val made = players()
        val first = scope.async { runCatching { player.play(address, "First") } }
        shadowOf(Looper.getMainLooper()).idle()
        player.stopNow()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(first.getCompleted().isFailure)
        assertNull(main { player.now() }.getCompleted())
        assertTrue(made.all(::ended))
    }

    @Test fun theEndOfAReplacedSoundOrServiceDoesNotStopTheNext() {
        addSecond()
        play()
        val old = service()
        val first = player.loaded
        val next = main { player.play(second, "Second") }
        assertEquals("Second", next.getCompleted().title)
        player.stopIf(first)
        old.destroy()
        assertEquals("Second", main { player.now() }.getCompleted()!!.title)
        service().destroy()
        assertNull(main { player.now() }.getCompleted())
    }

    @Test fun anUnreadableAddressIsAnError() {
        val r = scope.async { runCatching { player.play("content://media/none", "x") } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
        assertTrue(r.getCompleted().isFailure)
    }
}
