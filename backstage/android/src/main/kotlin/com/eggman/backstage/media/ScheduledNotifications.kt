package com.eggman.backstage.media

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.eggman.backstage.R
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.notify.Notifications
import com.eggman.backstage.schedule.AlarmPort
import com.eggman.backstage.schedule.ScheduleStorage
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

enum class NotificationRepeat { NONE, DAILY, WEEKLY }

/** A notification the user asked for. [local] is wall-clock time; without it the instant [atMs] stays the same in every time zone. */
data class PlannedNotification(
    val id: String, val title: String, val text: String, val atMs: Long, val local: LocalDateTime?,
    val repeat: NotificationRepeat = NotificationRepeat.NONE,
    /** The chat that opens with a tap. */
    val thread: String? = null,
)

/** The plan itself: storage, times and alarms, without Android. */
class NotificationPlan(
    private val storage: ScheduleStorage, private val alarms: AlarmPort, private val show: (PlannedNotification) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val lock = Any()

    fun list(): List<PlannedNotification> = synchronized(lock) { load().sortedBy { it.atMs } }

    fun add(title: String, text: String, atMs: Long, local: LocalDateTime?, repeat: NotificationRepeat, thread: String?): PlannedNotification = synchronized(lock) {
        val stored = read()
        val all = stored.items
        require(all.size < MAX) { "There are already $MAX scheduled notifications. Cancel one first (notification_cancel)." }
        val item = PlannedNotification("n${stored.next}", title, text, atMs, local, repeat, thread)
        save(all + item, stored.next + 1)
        arm(item)
        item
    }

    fun cancel(id: String): PlannedNotification? = synchronized(lock) {
        val all = load()
        val item = all.firstOrNull { it.id == id } ?: return null
        alarms.disarm(id)
        save(all - item)
        item
    }

    /** The alarm of [id] went off. An alarm that comes before its time (the clock was set back) is only armed again. */
    fun fire(id: String) = synchronized(lock) { settle(load().filter { it.id == id }) }

    /** After a restart, an update or a change of clock or time zone: shows what was missed and arms the rest again. */
    fun restore() = synchronized(lock) {
        val now = clock()
        save(load().map { p -> if (p.atMs > now && p.local != null) p.copy(atMs = instant(p.local)) else p })
        settle(load())
    }

    private fun settle(items: List<PlannedNotification>) {
        val now = clock()
        for (p in items) {
            if (p.atMs > now) { arm(p); continue }
            val next = next(p, now)
            // Stored before it is shown: a crash in between loses one notification instead of repeating it for ever.
            save(load().mapNotNull { if (it.id == p.id) next else it })
            if (next == null) alarms.disarm(p.id) else arm(next)
            show(p)
        }
    }

    private fun next(p: PlannedNotification, now: Long): PlannedNotification? {
        if (p.repeat == NotificationRepeat.NONE) return null
        val step = if (p.repeat == NotificationRepeat.DAILY) 1L else 7L
        var at = p.local ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(p.atMs), zone())
        val today = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone())
        val steps = java.time.Duration.between(at, today).toDays() / step
        at = at.plusDays(steps.coerceAtLeast(0) * step)
        while (instant(at) <= now) at = at.plusDays(step)
        return p.copy(atMs = instant(at), local = at)
    }

    private fun instant(local: LocalDateTime) = local.atZone(zone()).toInstant().toEpochMilli()

    private fun arm(p: PlannedNotification) = alarms.arm(p.id, p.atMs, alarms.canScheduleExact())

    /** [next] is the number of the next id. It only grows: a shown notification keeps its id for as long as it is visible. */
    private class Stored(val items: List<PlannedNotification>, val next: Long)

    private fun read(): Stored {
        val text = storage.load() ?: return Stored(emptyList(), 1)
        val root = runCatching { JSONObject(text) }.getOrNull()
        val items = items(root?.optJSONArray("items") ?: runCatching { JSONArray(text) }.getOrDefault(JSONArray()))
        // A plain list has no counter; its ids are at most MAX, and shown ones may still be visible.
        val next = root?.optLong("next")?.takeIf { it > 0 } ?: (MAX + 1L)
        return Stored(items, maxOf(next, (items.mapNotNull { it.id.removePrefix("n").toLongOrNull() }.maxOrNull() ?: 0) + 1))
    }

    private fun load(): List<PlannedNotification> = read().items

    private fun items(a: JSONArray): List<PlannedNotification> =
        (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                PlannedNotification(o.getString("id"), o.getString("title"), o.optString("text"), o.getLong("at"),
                    o.optString("local").ifEmpty { null }?.let(LocalDateTime::parse),
                    NotificationRepeat.entries.first { it.name == o.getString("repeat") }, o.optString("thread").ifEmpty { null })
            }.getOrNull()
        }

    private fun save(items: List<PlannedNotification>, next: Long = read().next) = storage.save(JSONObject().put("next", next).put("items", JSONArray(items.map {
        JSONObject().put("id", it.id).put("title", it.title).put("text", it.text).put("at", it.atMs)
            .put("local", it.local?.toString().orEmpty()).put("repeat", it.repeat.name).put("thread", it.thread.orEmpty())
    })).toString())

    companion object {
        const val MAX = 50
    }
}

/** Android side of [NotificationPlan]. */
object ScheduledNotifications {
    const val CHANNEL = "bs_reminders"
    internal const val ACTION_FIRE = "com.eggman.backstage.media.NOTIFY"
    private const val NOTIFICATION = 0x4253_0008

    @Volatile private var instance: NotificationPlan? = null

    fun plan(context: Context): NotificationPlan = instance ?: synchronized(this) {
        instance ?: context.applicationContext.let { app -> NotificationPlan(Prefs(app), Alarms(app), { show(app, it) }) }.also { instance = it }
    }

    internal fun reset() { instance = null }

    fun allowed(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun show(context: Context, p: PlannedNotification) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Scheduled notifications", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "Notifications you asked the agent to show at a certain time" })
        nm.notify(p.id, NOTIFICATION, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.bs_ic_agent)
            .setContentTitle(p.title)
            .setContentText(p.text)
            .setStyle(Notification.BigTextStyle().bigText(p.text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setShowWhen(true).setWhen(p.atMs)
            .setAutoCancel(true)
            .setContentIntent(Notifications.openThreadIntent(context, p.thread))
            .build())
    }

    private class Prefs(context: Context) : ScheduleStorage {
        private val prefs = context.getSharedPreferences("backstage_notifications", Context.MODE_PRIVATE)
        override fun load(): String? = prefs.getString("planned", null)
        override fun save(json: String) = prefs.edit().putString("planned", json).apply()
    }

    private class Alarms(private val context: Context) : AlarmPort {
        private val manager get() = context.getSystemService(AlarmManager::class.java)
        override fun canScheduleExact(): Boolean = manager?.canScheduleExactAlarms() == true

        override fun arm(taskId: String, atMs: Long, exact: Boolean) {
            val m = manager ?: return
            val alarm = pending(taskId, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
            try {
                if (exact) return m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarm)
            } catch (_: SecurityException) {
                // The user took the permission back in this moment: the inexact alarm below works without it.
            }
            m.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, alarm)
        }

        override fun disarm(taskId: String) {
            pending(taskId, PendingIntent.FLAG_NO_CREATE)?.let { manager?.cancel(it); it.cancel() }
        }

        private fun pending(id: String, flag: Int): PendingIntent? = PendingIntent.getBroadcast(context, 0,
            Intent(context, ScheduledNotificationReceiver::class.java).setAction(ACTION_FIRE).setData(Uri.parse("backstage-notification://planned/$id")),
            PendingIntent.FLAG_IMMUTABLE or flag)
    }
}

/** Alarms of [ScheduledNotifications], and the system events after which they must be armed again (not exported). */
class ScheduledNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment
        val work: (NotificationPlan) -> Unit = when (intent.action) {
            ScheduledNotifications.ACTION_FIRE -> { plan -> if (id != null) plan.fire(id) }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> { plan -> plan.restore() }
            else -> return
        }
        val pending = goAsync()
        SurfaceScope.launch {
            try {
                work(ScheduledNotifications.plan(context))
            } finally {
                pending?.finish()
            }
        }
    }
}
