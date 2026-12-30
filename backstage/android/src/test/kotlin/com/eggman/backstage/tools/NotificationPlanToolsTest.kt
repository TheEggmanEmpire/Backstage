package com.eggman.backstage.tools

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.media.MediaDates
import com.eggman.backstage.media.NotificationPlan
import com.eggman.backstage.schedule.AlarmPort
import com.eggman.backstage.schedule.ScheduleStorage
import com.eggman.backstage.testutil.FakeServices
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class NotificationPlanToolsTest {
    private val services = FakeServices() // 2025-12-29 10:20 in Berlin
    private val zone = ZoneId.of("Europe/Berlin")
    private var allowed = true
    private var stored: String? = null
    private val plan = NotificationPlan(
        object : ScheduleStorage { override fun load() = stored; override fun save(json: String) { stored = json } },
        object : AlarmPort {
            override fun canScheduleExact() = false
            override fun arm(taskId: String, atMs: Long, exact: Boolean) = Unit
            override fun disarm(taskId: String) = Unit
        }, {}, { services.now }, { zone })
    private val tools = ToolRegistry(NotificationPlanTools.all({ plan }, { allowed }))
    private val hooks = RecordingHooks()
    private fun run(name: String, args: String = "{}", request: TaskRequest? = null) =
        runBlocking { tools.execute(TaskContext(TestToolContext(services = services, hooks = hooks), request), name, JSONObject(args)) }
    private fun due(at: String?, minutes: Int? = null) = NotificationPlanTools.due(at, minutes, services.now, zone)

    @Test fun timesAreTheNextLocalOnes() {
        assertEquals("2025-12-29 18:05", MediaDates.show(due("18:05").atMs, zone))
        assertEquals("2025-12-30 09:00", MediaDates.show(due("9:00").atMs, zone))
        assertEquals("2026-01-02 07:30", MediaDates.show(due("2026-01-02 07:30").atMs, zone))
        assertEquals(services.now + 600_000, due(null, 10).atMs)
        assertEquals(null, due(null, 10).local)
        listOf("2025-12-29 10:00", "2028-01-01 10:00", "25:00", "tomorrow", "2026-02-30 10:00").forEach { assertThrows(it, ToolArgumentException::class.java) { due(it) } }
        listOf(0, -5, 600_000).forEach { assertThrows(ToolArgumentException::class.java) { due(null, it) } }
        assertThrows(ToolArgumentException::class.java) { due(null, null) }
        assertThrows(ToolArgumentException::class.java) { due("9:00", 5) }
    }

    @Test fun scheduleListAndCancelWithoutAQuestion() {
        val request = TaskRequest("x", Source.CHAT, attachments = mapOf(AgentControllerImpl.THREAD_KEY to "thread-1"))
        val r = run("notification_schedule", """{"title":"Tea \"now\"","text":"Two\nlines","at":"18:00","repeat":"daily"}""", request)
        assertEquals("Scheduled “Tea \"now\"” for 2025-12-29 18:00, daily. Its id is n1.", r.text)
        assertEquals("thread-1", plan.list().single().thread)
        val listed = JSONObject(run("notification_list_scheduled").text).getJSONArray("notifications").getJSONObject(0)
        assertEquals("Two\nlines", listed.getString("text"))
        assertEquals("daily", listed.getString("repeat"))
        assertFalse(run("notification_cancel", """{"id":"n1"}""").isError)
        assertTrue(run("notification_cancel", """{"id":"n1"}""").isError)
        assertTrue(hooks.asked.isEmpty())
    }

    @Test fun limitsAndPermission() {
        listOf("""{"title":" ","in_minutes":5}""", """{"title":"${"x".repeat(101)}","in_minutes":5}""",
            """{"title":"a","text":"${"x".repeat(1001)}","in_minutes":5}""", """{"title":"a","in_minutes":5,"repeat":"hourly"}""", """{"title":"a"}""").forEach {
            assertTrue(run("notification_schedule", it).isError)
        }
        repeat(NotificationPlan.MAX) { assertFalse(run("notification_schedule", """{"title":"a","text":"${"x".repeat(1000)}","in_minutes":5}""").isError) }
        assertTrue(run("notification_schedule", """{"title":"a","in_minutes":5}""").text.contains("Cancel one first"))
        assertTrue(run("notification_list_scheduled").text.length <= MediaToolSupport.MAX_TEXT)
        allowed = false
        assertFalse(tools["notification_schedule"]!!.offered)
        assertTrue(run("notification_schedule", """{"title":"a","in_minutes":5}""").text.contains("may not show notifications"))
    }

    @Test fun someoneElsesMessageNeedsAnApproval() {
        hooks.approve = false
        assertTrue(run("notification_schedule", """{"title":"a","in_minutes":5}""", TaskRequest("x", Source.RULE)).isError)
        assertTrue(plan.list().isEmpty())
    }
}
