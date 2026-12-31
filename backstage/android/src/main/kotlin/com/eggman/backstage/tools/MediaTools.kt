package com.eggman.backstage.tools

import com.eggman.backstage.BuildConfig
import com.eggman.backstage.init.Backstage
import com.eggman.backstage.media.AgentPlayer
import com.eggman.backstage.media.AndroidOtherPlayers
import com.eggman.backstage.media.AndroidPhotoLibrary
import com.eggman.backstage.media.ScheduledNotifications
import com.eggman.backstage.media.VoskEngine

/** Playback, transcription and notifications. The Play build plays no sound itself: it has no media playback service. */
object MediaTools {
    /** Null where there is no Android, so that no tool is offered. */
    private fun <T> android(make: (android.content.Context) -> T): T? = runCatching { make(Backstage.context) }.getOrNull()

    private fun players(): List<Tool> = if (BuildConfig.PLAY_DISTRIBUTION) listOf(MediaControlTool(null, { android(::AndroidOtherPlayers) }))
    else listOf(
        MediaPlayTool({ android(AgentPlayer::of) }, { android(::AndroidPhotoLibrary) }, MediaToolSupport.files),
        MediaControlTool({ android(AgentPlayer::of) }, { android(::AndroidOtherPlayers) }),
    )

    fun all(): List<Tool> = players() + AudioTranscribeTool({ android(::VoskEngine) }, MediaToolSupport.files) + NotificationPlanTools.all({ android(ScheduledNotifications::plan) }, { android(ScheduledNotifications::allowed) == true })
}
