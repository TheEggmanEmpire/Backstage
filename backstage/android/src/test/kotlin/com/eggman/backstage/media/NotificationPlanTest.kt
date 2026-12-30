package com.eggman.backstage.media

import com.eggman.backstage.schedule.AlarmPort
import com.eggman.backstage.schedule.ScheduleStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class NotificationPlanTest {
    private var zone = ZoneId.of("Europe/Berlin")
    private var now = at("2026-03-28T10:00")
    private val alarms = LinkedHashMap<String, Long>()
    private val shown = ArrayList<String>()
    private var stored: String? = null

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun plan() = NotificationPlan(
        object : ScheduleStorage { override fun load() = stored; override fun save(json: String) { stored = json } },
        object : AlarmPort {
            override fun canScheduleExact() = true
            override fun arm(taskId: String, atMs: Long, exact: Boolean) { alarms[taskId] = atMs }
            override fun disarm(taskId: String) { alarms.remove(taskId) }
        },
        { shown += it.title }, { now }, { zone },
    )
    private fun NotificationPlan.put(text: String, repeat: NotificationRepeat = NotificationRepeat.NONE) =
        add(text, "", at(text), LocalDateTime.parse(text), repeat, null)

    @Test fun aSingleNotificationIsShownOnce() {
        val p = plan().put("2026-03-28T11:00")
        assertEquals(p.atMs, alarms[p.id])
        now = p.atMs
        plan().fire(p.id)
        plan().fire(p.id)
        assertEquals(1, shown.size)
        assertTrue(alarms.isEmpty() && plan().list().isEmpty())
    }

    @Test fun dailyKeepsTheWallClockTimeWhenTheClocksChange() {
        val p = plan().put("2026-03-28T11:00", NotificationRepeat.DAILY)
        now = p.atMs + 500
        plan().fire(p.id)
        assertEquals(at("2026-03-29T11:00"), alarms[p.id])
        assertEquals(23 * 3_600_000L, alarms.getValue(p.id) - p.atMs)
    }

    @Test fun missedOnesAreShownOnceAfterARestart() {
        val once = plan().put("2026-03-28T11:00")
        val weekly = plan().put("2026-03-28T12:00", NotificationRepeat.WEEKLY)
        val later = plan().put("2026-05-01T12:00")
        alarms.clear()
        now = at("2026-04-20T09:00")
        plan().restore()
        assertEquals(listOf(once.title, weekly.title), shown)
        assertEquals(mapOf(weekly.id to at("2026-04-25T12:00"), later.id to later.atMs), alarms)
    }

    @Test fun wallClockTimesFollowTheTimeZoneAndCountdownsDoNot() {
        val wall = plan().put("2026-03-28T20:00")
        val countdown = plan().add("c", "", now + 60_000, null, NotificationRepeat.NONE, null)
        zone = ZoneId.of("America/New_York")
        plan().restore()
        assertEquals(at("2026-03-28T20:00"), alarms[wall.id])
        assertEquals(countdown.atMs, alarms[countdown.id])
        assertTrue(shown.isEmpty())
    }

    @Test fun anAlarmBeforeItsTimeIsArmedAgain() {
        val p = plan().put("2026-03-28T11:00")
        plan().fire(p.id)
        assertTrue(shown.isEmpty())
        assertEquals(p.atMs, alarms[p.id])
    }

    @Test fun cancelAndLimit() {
        val p = plan()
        repeat(NotificationPlan.MAX) { p.add("t$it", "", now + 60_000, null, NotificationRepeat.NONE, "th") }
        assertThrows(IllegalArgumentException::class.java) { p.add("x", "", now + 60_000, null, NotificationRepeat.NONE, null) }
        assertEquals("t4", p.cancel("n5")?.title)
        assertNull(p.cancel("n5"))
        assertEquals(NotificationPlan.MAX - 1, alarms.size)
        assertEquals("n51", p.add("new \"quoted\"\n🎉", "", now + 60_000, null, NotificationRepeat.NONE, null).id)
        assertEquals("th", p.list().first().thread)
    }

    @Test fun aShownNotificationKeepsItsIdForItself() {
        val first = plan().put("2026-03-28T11:00")
        now = first.atMs
        plan().fire(first.id)
        assertTrue(plan().list().isEmpty())
        assertEquals("n2", plan().put("2026-03-28T12:00").id)
        plan().cancel("n2")
        plan().restore()
        assertEquals("n3", plan().put("2026-03-28T12:00").id)
    }

    @Test fun aStoredListWithoutACounterIsRead() {
        plan().put("2026-03-28T11:00")
        stored = org.json.JSONObject(stored!!).getJSONArray("items").toString()
        assertEquals("n1", plan().list().single().id)
        assertEquals("n51", plan().put("2026-03-28T12:00").id)
        assertEquals(2, plan().list().size)
    }

    @Test fun damagedStorageLosesOnlyTheDamagedEntries() {
        plan().put("2026-03-28T11:00")
        stored = stored!!.dropLast(2) + ",{\"id\":\"bad\"},5]}"
        assertEquals(1, plan().list().size)
        stored = "nonsense"
        assertTrue(plan().list().isEmpty())
    }
}
