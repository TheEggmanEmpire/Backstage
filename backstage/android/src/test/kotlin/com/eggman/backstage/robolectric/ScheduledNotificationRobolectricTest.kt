package com.eggman.backstage.robolectric

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import com.eggman.backstage.media.NotificationRepeat
import com.eggman.backstage.media.ScheduledNotificationReceiver
import com.eggman.backstage.media.ScheduledNotifications
import com.eggman.backstage.notify.OpenThreadActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
class ScheduledNotificationRobolectricTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val notes get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    @Before fun setUp() { ScheduledNotifications.reset(); ShadowAlarmManager.setCanScheduleExactAlarms(true) }
    @After fun tearDown() = ScheduledNotifications.reset()

    private fun add(inMs: Long, thread: String? = "thread-1") =
        ScheduledNotifications.plan(app).add("Tea", "is ready", System.currentTimeMillis() + inMs, null, NotificationRepeat.NONE, thread)

    private fun receive(intent: Intent, done: () -> Boolean) {
        ScheduledNotificationReceiver().onReceive(app, intent)
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue(done())
    }

    @Test fun theAlarmShowsTheNotificationThatOpensItsChat() {
        val p = add(1)
        val alarm = alarms.scheduledAlarms.single()
        assertEquals(p.atMs, alarm.triggerAtTime)
        Thread.sleep(5)
        receive(shadowOf(alarm.operation).savedIntent) { notes.isNotEmpty() }
        val note = notes.single()
        assertEquals("Tea", note.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(ScheduledNotifications.CHANNEL, note.channelId)
        val tap = shadowOf(note.contentIntent).savedIntent
        assertEquals(OpenThreadActivity::class.java.name, tap.component!!.className)
        assertEquals("thread-1", tap.getStringExtra(OpenThreadActivity.EXTRA_THREAD))
        assertTrue(ScheduledNotifications.plan(app).list().isEmpty())
    }

    @Test fun aRestartArmsThePlanAgain() {
        val a = add(60_000); val b = add(120_000)
        assertEquals(2, alarms.scheduledAlarms.size)
        alarms.scheduledAlarms.toList().forEach { app.getSystemService(AlarmManager::class.java).cancel(it.operation!!) }
        ScheduledNotifications.reset()
        receive(Intent(Intent.ACTION_BOOT_COMPLETED)) { alarms.scheduledAlarms.size == 2 }
        assertEquals(listOf(a.atMs, b.atMs), alarms.scheduledAlarms.map { it.triggerAtTime }.sorted())
        ScheduledNotifications.plan(app).cancel(a.id)
        assertEquals(listOf(b.atMs), alarms.scheduledAlarms.map { it.triggerAtTime })
    }

    @Test fun withoutExactAlarmsTheAlarmIsInexact() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        add(60_000)
        assertEquals(1, alarms.scheduledAlarms.size)
    }
}
