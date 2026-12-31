package com.eggman.backstage.voice

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.eggman.backstage.R
import com.eggman.backstage.notify.Notifications
import com.eggman.backstage.notify.NotifyChannels
import com.eggman.backstage.ui.settings.SettingsStores

/**
 * Notifications that ask the user to start listening again. Android does not let a boot receiver start a microphone
 * service, so nothing here starts [WakeWordService]: only the user's tap does, through [WakeWordResumeActivity].
 */
object WakeWordAlerts {
    fun onBoot(context: Context) {
        val app = context.applicationContext
        val settings = SettingsStores.get(app)
        if (!settings.wakeWordEnabled || !WakeWord.modelInstalled(app)) return
        show(app, "Wake word paused after restart", "Tap Resume to listen for \"${settings.wakePhrase}\" again.", action = "Resume")
    }

    fun show(context: Context, title: String, text: String, action: String = "Retry") {
        val app = context.applicationContext
        val resume = PendingIntent.getActivity(
            app, 7, Intent(app, WakeWordResumeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        app.getSystemService(NotificationManager::class.java)?.notify(
            Notifications.ID_WAKE_WORD_ALERT,
            Notification.Builder(app, NotifyChannels.WAKE_WORD_ALERTS)
                .setSmallIcon(R.drawable.bs_ic_agent)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(resume)
                .addAction(Notification.Action.Builder(Icon.createWithResource(app, R.drawable.bs_ic_agent), action, resume).build())
                .build(),
        )
    }
}
