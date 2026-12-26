package com.eggman.backstage.rules

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class RuleNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        val runtime = AutomationRules.install(applicationContext)
        runtime.connected(this, runCatching { activeNotifications.orEmpty().toList() }.getOrDefault(emptyList()))
    }

    override fun onListenerDisconnected() {
        AutomationRules.current?.disconnected(this)
    }

    override fun onDestroy() {
        AutomationRules.current?.disconnected(this)
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        AutomationRules.current?.posted(this, sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        AutomationRules.current?.removed(this, sbn.key)
    }

    internal fun active(key: String): StatusBarNotification? =
        runCatching { getActiveNotifications(arrayOf(key))?.firstOrNull { it.key == key } }.getOrNull()

    internal fun read(sbn: StatusBarNotification): RuleNotification? = runCatching {
        val n = sbn.notification
        val ignored = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        if (sbn.packageName == packageName || n.flags and ignored != 0 || n.category == Notification.CATEGORY_PROGRESS ||
            n.extras.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 || n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        ) return null

        val extras = n.extras
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable::class.java)
        val last = messages?.let(Notification.MessagingStyle.Message::getMessagesFromBundleArray)?.lastOrNull()
        val person = last?.senderPerson
        val title = extras.getCharSequence(Notification.EXTRA_TITLE).bounded(500)
        val body = (last?.text ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)).bounded(10_000)
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).bounded(500)
        val sender = if (last != null) person?.name.bounded(500) else title
        val self = extras.getParcelable(Notification.EXTRA_MESSAGING_PERSON, Person::class.java)
        val outgoing = last != null && (person == null || self != null && samePerson(person, self))
        val channelConversation = n.shortcutId?.takeIf(String::isNotBlank)?.let { "shortcut:$it" }
            ?: conversationTitle.takeIf(String::isNotBlank)?.let { "title:$it" }
            ?: person?.let { it.key ?: it.uri ?: sender.takeIf(String::isNotBlank) }?.let { "person:$it" }
            ?: "key:${sbn.key}"
        if (title.isBlank() && body.isBlank()) return null
        RuleNotification(sbn.key, sbn.packageName, "${sbn.user}:$channelConversation", title, sender, body, conversationTitle, outgoing)
    }.getOrNull()

    private fun CharSequence?.bounded(limit: Int): String = this?.take(limit)?.toString()?.trim().orEmpty()

    private fun samePerson(a: Person, b: Person): Boolean = when {
        a.key != null && b.key != null -> a.key == b.key
        a.uri != null && b.uri != null -> a.uri == b.uri
        else -> false
    }

    internal data class Reply(val action: PendingIntent, val input: RemoteInput) {
        val identity get() = action to input.resultKey

        fun send(service: RuleNotificationListener, text: String) {
            val intent = Intent()
            RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, text) })
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            action.send(service, 0, intent)
        }
    }

    internal fun reply(sbn: StatusBarNotification): Reply? {
        val candidates = sbn.notification.actions.orEmpty().mapNotNull { action ->
            val input = action.remoteInputs.orEmpty().filter { it.allowFreeFormInput }.singleOrNull() ?: return@mapNotNull null
            val target = action.actionIntent ?: return@mapNotNull null
            if (target.creatorPackage != sbn.packageName) return@mapNotNull null
            action to Reply(target, input)
        }
        return candidates.filter { it.first.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }.singleOrNull()?.second
            ?: candidates.singleOrNull()?.takeIf { it.first.semanticAction == Notification.Action.SEMANTIC_ACTION_NONE }?.second
    }
}
