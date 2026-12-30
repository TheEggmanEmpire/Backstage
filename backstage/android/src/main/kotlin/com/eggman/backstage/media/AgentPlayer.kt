package com.eggman.backstage.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.eggman.backstage.R
import com.eggman.backstage.notify.Notifications
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** What a player does at the moment. [app] is null for Backstage's own player. */
data class NowPlaying(val title: String, val playing: Boolean, val positionMs: Long, val durationMs: Long, val app: String? = null, val artist: String = "")

/** Backstage's own player: one sound at a time, in the background, always with a notification that can stop it. */
interface OwnPlayer {
    /** Null when nothing is loaded. */
    suspend fun now(): NowPlaying?
    /** Plays the sound at [address] (a content:, file: or https: address). Throws [IOException] with a readable text when it cannot. */
    suspend fun play(address: String, title: String): NowPlaying
    suspend fun pause()
    suspend fun resume()
    suspend fun seek(positionMs: Long)
    suspend fun stop()
}

/** All state lives on the main thread, like [MediaPlayer] and [MediaSession] expect. */
class AgentPlayer private constructor(private val context: Context) : OwnPlayer {
    private class Track(val player: MediaPlayer, val title: String, val session: MediaSession) {
        /** Paused by a call or another app's short sound: it goes on by itself. */
        var resumeAfterLoss = false
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private var track: Track? = null
    /** The answer the running [play] waits for. Null, or another one, once that call was replaced or stopped. */
    private var preparing: CompletableDeferred<String?>? = null
    /** What is loaded, to tell one sound from the next. */
    internal val loaded: Any? get() = track
    /** The running [MediaPlaybackService], told about every change. */
    internal var onChange: (() -> Unit)? = null
    internal var hasSound: (MediaPlayer) -> Boolean = { p -> p.trackInfo.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } }

    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change ->
            val t = track
            when {
                t == null -> Unit
                change == AudioManager.AUDIOFOCUS_GAIN -> if (t.resumeAfterLoss) resumeNow()
                change == AudioManager.AUDIOFOCUS_LOSS -> pauseNow()
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    val was = t.player.isPlaying || t.resumeAfterLoss
                    pauseNow()
                    t.resumeAfterLoss = was
                }
            }
        }, Handler(Looper.getMainLooper())).build()

    /** Headphones pulled out: silence instead of the loudspeaker. */
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = pauseNow()
    }

    override suspend fun now(): NowPlaying? = withContext(Dispatchers.Main) { snapshot() }

    internal fun snapshot(): NowPlaying? = track?.let {
        NowPlaying(it.title, it.player.isPlaying, it.player.currentPosition.toLong(), it.player.duration.toLong().coerceAtLeast(0))
    }

    override suspend fun play(address: String, title: String): NowPlaying = withContext(Dispatchers.Main) {
        stopNow()
        val uri = Uri.parse(address)
        val player = MediaPlayer()
        val ready = CompletableDeferred<String?>()
        var kept = false
        try {
            preparing = ready
            player.setAudioAttributes(attributes)
            player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            player.setOnPreparedListener { ready.complete(null) }
            player.setOnErrorListener { _, _, extra -> ready.complete("This file or stream cannot be played (error $extra)."); true }
            try {
                // A web address was checked with all its redirects; the player itself must not leave that host.
                if (uri.scheme == "https") player.setDataSource(context, uri, mapOf("android-allow-cross-domain-redirect" to "0"))
                else player.setDataSource(context, uri)
                player.prepareAsync()
            } catch (e: Exception) {
                throw IOException("This file or stream cannot be played.", e)
            }
            val problem = withTimeoutOrNull(PREPARE_MS) { ready.await() ?: "" } ?: "The stream did not start within ${PREPARE_MS / 1000} seconds."
            // The answer may have come just before another call replaced this one.
            if (preparing !== ready) throw IOException(REPLACED)
            if (problem.isNotEmpty()) throw IOException(problem)
            if (!hasSound(player)) throw IOException("This file has no sound to play.")
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw IOException("Another app needs the sound right now (for example a call). Try again later.")
            val own = Track(player, title, session(title, player.duration.toLong()))
            player.setOnCompletionListener { stopIf(own) }
            player.setOnErrorListener { _, _, _ -> stopIf(own); true }
            track = own
            preparing = null
            kept = true
            try {
                context.startForegroundService(Intent(context, MediaPlaybackService::class.java))
            } catch (e: IllegalStateException) {
                stopNow()
                throw IOException("Android does not let Backstage start playback from the background. Open Backstage and try again.", e)
            }
            context.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED)
            player.start()
            changed()
            snapshot()!!
        } finally {
            if (!kept) player.release()
            if (preparing === ready) preparing = null
        }
    }

    private fun session(title: String, durationMs: Long) = MediaSession(context, "Backstage").apply {
        val own = this
        fun ifOwn(action: () -> Unit) { if (track?.session === own) action() }
        setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs).build())
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() = ifOwn { resumeNow() }
            override fun onPause() = ifOwn { pauseNow() }
            override fun onStop() = ifOwn { stopNow() }
            override fun onSeekTo(pos: Long) = ifOwn { seekNow(pos) }
        }, Handler(Looper.getMainLooper()))
        isActive = true
    }

    override suspend fun pause() = withContext(Dispatchers.Main) { pauseNow() }
    override suspend fun resume() = withContext(Dispatchers.Main) { resumeNow() }
    override suspend fun seek(positionMs: Long) = withContext(Dispatchers.Main) { seekNow(positionMs) }
    override suspend fun stop() = withContext(Dispatchers.Main) { stopNow() }

    internal fun pauseNow() {
        val t = track ?: return
        t.resumeAfterLoss = false
        if (t.player.isPlaying) t.player.pause()
        changed()
    }

    internal fun resumeNow() {
        val t = track ?: return
        t.resumeAfterLoss = false
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        t.player.start()
        changed()
    }

    private fun seekNow(positionMs: Long) {
        val t = track ?: return
        t.player.seekTo(positionMs.coerceIn(0, t.player.duration.toLong().coerceAtLeast(0)), MediaPlayer.SEEK_CLOSEST)
        changed(positionMs)
    }

    /** Stops [own], a value of [loaded], unless another sound has taken its place. */
    internal fun stopIf(own: Any?) { if (own != null && track === own) stopNow() }

    /** Stops the sound, and also one that is still being prepared: its [play] fails and releases its player. */
    internal fun stopNow() {
        preparing?.complete(REPLACED)
        preparing = null
        val t = track ?: return
        track = null
        runCatching { context.unregisterReceiver(noisy) }
        audio.abandonAudioFocusRequest(focus)
        t.session.release()
        t.player.release()
        // A service that is only about to start finds nothing loaded and ends by itself.
        onChange?.invoke()
    }

    private fun changed(positionMs: Long? = null) {
        val t = track ?: return
        val playing = t.player.isPlaying
        t.session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, positionMs ?: t.player.currentPosition.toLong(), if (playing) 1f else 0f)
            .build())
        onChange?.invoke()
    }

    /** A plain notification: Android's media style would replace the Stop button with its own controls. */
    internal fun notification(service: Service): Notification {
        val now = snapshot()
        fun action(label: String, action: String) = Notification.Action.Builder(Icon.createWithResource(service, R.drawable.bs_ic_agent), label,
            PendingIntent.getService(service, 0, Intent(service, MediaPlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)).build()
        return Notification.Builder(service, CHANNEL)
            .setSmallIcon(R.drawable.bs_ic_agent)
            .setContentTitle(now?.title ?: "Playback")
            .setContentText(if (now?.playing == true) "Playing" else "Paused")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(Notifications.openAppIntent(service))
            .addAction(if (now?.playing == true) action("Pause", ACTION_PAUSE) else action("Play", ACTION_RESUME))
            .addAction(action("Stop", ACTION_STOP))
            .build()
    }

    companion object {
        const val CHANNEL = "bs_playback"
        internal const val NOTIFICATION = 0x4253_0007
        internal const val ACTION_PAUSE = "com.eggman.backstage.media.PAUSE"
        internal const val ACTION_RESUME = "com.eggman.backstage.media.RESUME"
        internal const val ACTION_STOP = "com.eggman.backstage.media.STOP"
        private const val PREPARE_MS = 30_000L
        private const val REPLACED = "Playback was stopped, or another sound was started, before this one was ready."

        @Volatile private var instance: AgentPlayer? = null
        fun of(context: Context): AgentPlayer = instance ?: synchronized(this) {
            instance ?: AgentPlayer(context.applicationContext).also { instance = it }
        }

        internal fun ensureChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Sound the agent plays, with pause and stop"
                    setShowBadge(false)
                })
        }
    }
}

/** Keeps the app alive while [AgentPlayer] has a sound loaded, and carries its notification. */
class MediaPlaybackService : Service() {
    private val player by lazy { AgentPlayer.of(this) }
    /** The sound this service was last shown for. A service that ends late must not stop the next one. */
    private var carried: Any? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show()
        when (intent?.action) {
            AgentPlayer.ACTION_PAUSE -> player.pauseNow()
            AgentPlayer.ACTION_RESUME -> player.resumeNow()
            AgentPlayer.ACTION_STOP -> player.stopNow()
        }
        player.onChange = ::update
        update()
        return START_NOT_STICKY
    }

    private fun update() {
        if (player.snapshot() != null) return show()
        player.onChange = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun show() {
        player.loaded?.let { carried = it }
        AgentPlayer.ensureChannel(this)
        startForeground(AgentPlayer.NOTIFICATION, player.notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    override fun onDestroy() {
        player.onChange = null
        player.stopIf(carried)
        super.onDestroy()
    }
}
