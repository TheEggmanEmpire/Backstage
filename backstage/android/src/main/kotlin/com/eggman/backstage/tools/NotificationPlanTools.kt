package com.eggman.backstage.tools

import com.eggman.backstage.agent.AgentControllerImpl
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.media.MediaDates
import com.eggman.backstage.media.NotificationPlan
import com.eggman.backstage.media.NotificationRepeat
import com.eggman.backstage.media.PlannedNotification
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** notification_schedule, notification_list_scheduled and notification_cancel. */
object NotificationPlanTools {
    /** When a notification is due: [local] for a wall-clock time, only [atMs] for “in … minutes”. */
    internal data class Due(val atMs: Long, val local: LocalDateTime?)

    private const val MAX_AHEAD_MINUTES = 366 * 24 * 60
    private val TIME = DateTimeFormatter.ofPattern("H:mm", Locale.ROOT)

    /** [plan] is null when Android is missing; [allowed]: the user lets the app show notifications. */
    internal fun all(plan: () -> NotificationPlan?, allowed: () -> Boolean): List<Tool> = listOf(Schedule(plan, allowed), Planned(plan), Cancel(plan))

    internal fun due(at: String?, inMinutes: Int?, nowMs: Long, zone: ZoneId): Due {
        if ((at == null) == (inMinutes == null)) throw ToolArgumentException("give either at or in_minutes")
        if (inMinutes != null) {
            if (inMinutes !in 1..MAX_AHEAD_MINUTES) throw ToolArgumentException("in_minutes must be 1 to $MAX_AHEAD_MINUTES")
            return Due(nowMs + inMinutes * 60_000L, null)
        }
        val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
        val value = at!!.trim()
        val local = try {
            if (value.length <= 5) LocalTime.parse(value, TIME).atDate(now.toLocalDate()).let { if (it.isAfter(now)) it else it.plusDays(1) }
            else LocalDateTime.parse(value.replace(' ', 'T'))
        } catch (_: DateTimeParseException) {
            throw ToolArgumentException("at must be YYYY-MM-DD HH:MM or HH:MM in the phone's local time")
        }
        val ms = local.atZone(zone).toInstant().toEpochMilli()
        if (ms <= nowMs) throw ToolArgumentException("$value is in the past; it is ${MediaDates.show(nowMs, zone)} now")
        if (ms - nowMs > MAX_AHEAD_MINUTES * 60_000L) throw ToolArgumentException("at must be within the next year")
        return Due(ms, local)
    }

    private fun json(p: PlannedNotification, zone: ZoneId): JSONObject = JSONObject().put("id", p.id).put("title", p.title).put("text", p.text)
        .put("next", MediaDates.show(p.atMs, zone)).put("repeat", p.repeat.name.lowercase())

    private class Schedule(private val plan: () -> NotificationPlan?, private val allowed: () -> Boolean) : Tool {
        override val name = "notification_schedule"
        override val description = "Show the user a notification at a later time, once, daily or weekly, also after a restart of the phone. " +
            "It only reminds; to have the agent do something later use create_scheduled_task."
        override val schema = Schema.obj(
            "title" to Schema.str("Up to 100 characters"), "text" to Schema.str("Up to 1000 characters"),
            "at" to Schema.str("Local time: YYYY-MM-DD HH:MM, or HH:MM for the next time the clock shows it"),
            "in_minutes" to Schema.int("Instead of at"), "repeat" to Schema.enum("Default: none", "none", "daily", "weekly"), required = listOf("title"),
        )
        override val targets = emptySet<TargetKind>()
        override val mutating = true
        override val offered: Boolean get() = runCatching { plan() != null && allowed() }.getOrDefault(false)

        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val p = plan() ?: return ToolResult.error("Notifications are not available here.")
            if (!allowed()) return ToolResult.error("Backstage may not show notifications. The user can allow it in Settings → Setup checklist → Notifications.")
            val title = args.string("title").trim()
            val text = args.optString("text")?.trim().orEmpty()
            if (title.isEmpty() || title.length > 100) throw ToolArgumentException("title must have 1 to 100 characters")
            if (text.length > 1000) throw ToolArgumentException("text must have at most 1000 characters")
            val repeat = (args.optString("repeat") ?: "none").let { r ->
                NotificationRepeat.entries.firstOrNull { it.name.equals(r, true) } ?: throw ToolArgumentException("repeat must be none, daily or weekly")
            }
            val zone = MediaToolSupport.zone(ctx)
            val due = due(args.optString("at"), args.optInt("in_minutes"), ctx.services.nowMs(), zone)
            val item = try {
                p.add(title, text, due.atMs, due.local, repeat, ctx.taskRequest?.attachments?.get(AgentControllerImpl.THREAD_KEY))
            } catch (e: IllegalArgumentException) {
                return ToolResult.error(e.message ?: "The notification could not be scheduled.")
            }
            return ToolResult("Scheduled “$title” for ${MediaDates.show(item.atMs, zone)}" +
                (if (repeat == NotificationRepeat.NONE) "" else ", ${repeat.name.lowercase()}") + ". Its id is ${item.id}.", data = json(item, zone))
        }
    }

    private class Planned(private val plan: () -> NotificationPlan?) : Tool {
        override val name = "notification_list_scheduled"
        override val description = "List the notifications planned with notification_schedule, with id and next time."
        override val schema = Schema.obj()
        override val targets = emptySet<TargetKind>()
        override val guarded = true
        override val offered: Boolean get() = runCatching { plan() != null }.getOrDefault(false)

        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val p = plan() ?: return ToolResult.error("Notifications are not available here.")
            val items = p.list()
            val zone = MediaToolSupport.zone(ctx)
            // Fifty of the longest texts do not fit into one answer.
            val limit = if (items.sumOf { it.text.length + it.title.length + 120 } > MediaToolSupport.MAX_TEXT) 200 else 1000
            val o = JSONObject().put("count", items.size).put("notifications", JSONArray(items.map {
                json(it.copy(text = if (it.text.length > limit) it.text.take(limit) + "… (cut)" else it.text), zone)
            }))
            return ToolResult(o.toString(), data = o)
        }
    }

    private class Cancel(private val plan: () -> NotificationPlan?) : Tool {
        override val name = "notification_cancel"
        override val description = "Cancel a notification planned with notification_schedule."
        override val schema = Schema.obj("id" to Schema.str("Id from notification_list_scheduled"), required = listOf("id"))
        override val targets = emptySet<TargetKind>()
        override val mutating = true
        override val offered: Boolean get() = runCatching { plan() != null }.getOrDefault(false)

        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val p = plan() ?: return ToolResult.error("Notifications are not available here.")
            val item = p.cancel(args.string("id").trim()) ?: return ToolResult.error("There is no scheduled notification with this id. notification_list_scheduled shows them.")
            return ToolResult("Cancelled “${item.title}”.")
        }
    }
}
