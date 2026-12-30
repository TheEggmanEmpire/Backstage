package com.eggman.backstage.tools

import com.eggman.backstage.init.Backstage
import com.eggman.backstage.media.AgentPlayer
import com.eggman.backstage.media.AndroidOtherPlayers
import com.eggman.backstage.media.AndroidPhotoLibrary
import com.eggman.backstage.media.ScheduledNotifications
import com.eggman.backstage.media.VoskEngine

/** Playback, transcription and notifications. */
object MediaTools {
    /** Null where there is no Android, so that no tool is offered. */
    private fun <T> android(make: (android.content.Context) -> T): T? = runCatching { make(Backstage.context) }.getOrNull()

    fun all(): List<Tool> = listOf(
        MediaPlayTool({ android(AgentPlayer::of) }, { android(::AndroidPhotoLibrary) }, MediaToolSupport.files),
        MediaControlTool({ android(AgentPlayer::of) }, { android(::AndroidOtherPlayers) }),
        AudioTranscribeTool({ android(::VoskEngine) }, MediaToolSupport.files),
    ) + NotificationPlanTools.all({ android(ScheduledNotifications::plan) }, { android(ScheduledNotifications::allowed) == true })
}
