package com.eggman.backstage.media

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.KeyEvent
import com.eggman.backstage.rules.AutomationAccess
import com.eggman.backstage.rules.RuleNotificationListener

enum class MediaAction { PAUSE, RESUME, STOP, SEEK, NEXT, PREVIOUS }

/** The players of other apps. */
interface OtherPlayers {
    /** The most recently used first; null when the user has not given notification access, which Android asks for this. */
    fun list(): List<NowPlaying>?
    /** Acts on the player of [app] (its name or package; null: the first one). False when there is none or it cannot do it. */
    fun act(app: String?, action: MediaAction, positionMs: Long): Boolean
    /** Presses a headset button; the app that played last answers it. */
    fun press(action: MediaAction): Boolean
}

class AndroidOtherPlayers(private val context: Context) : OtherPlayers {
    private fun controllers(): List<MediaController>? {
        if (!AutomationAccess.notificationGranted(context)) return null
        return try {
            context.getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(context, RuleNotificationListener::class.java)).filter { it.packageName != context.packageName }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun label(packageName: String): String = runCatching {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
    }.getOrDefault(packageName)

    override fun list(): List<NowPlaying>? = controllers()?.map { c ->
        val m = c.metadata
        NowPlaying(
            title = m?.getText(MediaMetadata.METADATA_KEY_TITLE)?.toString().orEmpty().take(300),
            playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
            positionMs = c.playbackState?.position?.coerceAtLeast(0) ?: 0,
            durationMs = m?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0) ?: 0,
            app = label(c.packageName),
            artist = m?.getText(MediaMetadata.METADATA_KEY_ARTIST)?.toString().orEmpty().take(300),
        )
    }

    override fun act(app: String?, action: MediaAction, positionMs: Long): Boolean {
        val c = controllers()?.firstOrNull { app == null || it.packageName.equals(app, true) || label(it.packageName).equals(app, true) } ?: return false
        val controls = c.transportControls
        when (action) {
            MediaAction.PAUSE -> controls.pause()
            MediaAction.RESUME -> controls.play()
            MediaAction.STOP -> controls.stop()
            MediaAction.NEXT -> controls.skipToNext()
            MediaAction.PREVIOUS -> controls.skipToPrevious()
            MediaAction.SEEK -> {
                if ((c.playbackState?.actions ?: 0) and PlaybackState.ACTION_SEEK_TO == 0L) return false
                controls.seekTo(positionMs)
            }
        }
        return true
    }

    override fun press(action: MediaAction): Boolean {
        val code = when (action) {
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.RESUME -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaAction.SEEK -> return false
        }
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return true
    }
}
