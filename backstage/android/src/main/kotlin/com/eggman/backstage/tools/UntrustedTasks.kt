package com.eggman.backstage.tools

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskRequest
import org.json.JSONObject

/**
 * Tasks that carry a stranger's words from the start: a notification rule hands the agent a message somebody else
 * wrote, and a chat that continues such a task still contains it. What such a task does must not outlive it, leave the
 * phone or widen its rights without a person's decision, so every tool asks except the ones in [FREE].
 */
object UntrustedTasks {
    fun untrusted(request: TaskRequest?): Boolean = request != null && (request.source == Source.RULE || request.untrusted)

    const val MEMORY = "Memory cannot be changed in a task that a notification started."
    const val SCHEDULES = "Scheduled tasks cannot be deleted in a task that a notification started."

    /** An approval in such a task covers the one action it describes, never the steps after it. */
    const val APPROVAL_WINDOW = -1

    /**
     * Tools that run without a question of their own: they look at the device, move around in apps (taps that send, pay
     * or delete still ask, see [SensitiveActionGuard]), talk to the user, or ask or refuse by themselves.
     */
    private val FREE = setOf(
        // looking
        "get_screen", "screenshot", "await_screen_change", "wait", "list_apps", "default_apps", "get_notifications",
        "get_calendars", "get_calendar_events", "get_weather", "get_weather_forecast", "list_scheduled_tasks",
        "list_skills", "use_skill", "read_skill_file", "list_notification_rules", "list_routines", "memory_search",
        "contacts_search", "clipboard_get", "location_get", "wifi_status", "bluetooth_status", "volume_get",
        "brightness_get", "dnd_get", "auto_rotate_get", "desktop_status", "desktop_window_list", "window_state",
        // moving around in apps
        "tap", "long_press", "swipe", "scroll", "type_text", "press_key", ActSequenceTool.NAME, "launch_app",
        "desktop_launch_app", "switch_screen", "window_control", "desktop_start", "desktop_restart", "desktop_presentation",
        "desktop_right_click", "desktop_scroll_wheel", "desktop_shortcut", "desktop_key_combo", "move_floating_widget",
        // the user and the task itself
        "ask_user", "confirm_action", "pending_user_action", "update_plan", "finish", SubAgentTools.CHILD,
        // ask or refuse by themselves
        "show_on_phone", "reply_to_notification", "adb_command", "omp_subagent", "omp_subagent_status",
        "omp_subagent_cancel", "run_skill_script", "memory_save", "create_scheduled_task", "delete_scheduled_task",
        "add_notification_rule", "delete_notification_rule", "save_routine", "run_routine",
    ) + SubAgentTools.MAIN

    /** Enter submits what was typed: a message, a form or an address that carries data to its server. */
    private fun sends(name: String, args: JSONObject): Boolean = when (name) {
        "type_text" -> Args(args).bool("submit", false) || args.optString("text").any { it == '\n' || it == '\r' }
        "press_key", "desktop_key_combo" -> args.keys().asSequence().any { args.opt(it).toString().contains("enter", true) }
        else -> false
    }

    /** What to ask before [tool] runs in the untrusted task of [request], or null when it needs no question. */
    fun question(request: TaskRequest?, tool: Tool, args: JSONObject): String? {
        if (!untrusted(request) || tool.irreversible || (tool.guarded || tool.name in FREE) && !sends(tool.name, args)) return null
        val shown = args.keys().asSequence().filter { it != "reason" }.sorted()
            .joinToString("\n") { "$it: ${if (it == "text" && Args(args).bool("secret", false)) "(hidden)" else JSONObject.wrap(args.opt(it))}" }
        return "Someone else's message started this task. Allow “${tool.name.replace('_', ' ')}”?" + if (shown.isEmpty()) "" else "\n\n$shown"
    }
}

/** The user's "Auto" switch [auto] for shell, script and OMP tools. It never applies to an [UntrustedTasks] task: those ask. */
internal fun ToolContext.autoApproves(auto: () -> Boolean): Boolean = !UntrustedTasks.untrusted(taskRequest) && auto()

/**
 * Null when [question] was approved: by the user's "Auto" switch [auto], or by a person who read it in full. Otherwise the
 * refusal to return. A direct MCP call has nobody to ask and is refused unless Auto is on.
 */
internal suspend fun ToolContext.approveOrRefuse(question: String, auto: () -> Boolean): ToolResult? {
    if (autoApproves(auto)) return null
    val hooks = hooks ?: return ToolResult.error("Refused: this needs the phone user's approval, which a direct MCP call cannot get. Use execute_task, or turn on Auto for it in Backstage settings.")
    return if (hooks.confirmAlways(question)) null
    else ToolResult.error("Not done: the user did not approve “${question.take(300)}”. Do not retry it unless the user asks again.")
}
