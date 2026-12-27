package com.eggman.backstage.tools

import com.eggman.backstage.agent.SubAgentHost
import com.eggman.backstage.agent.api.SubAgentScreen
import com.eggman.backstage.agent.SubAgentManager
import com.eggman.backstage.exec.TargetKind
import org.json.JSONObject

/**
 * Tools the main agent uses to start and steer subagents, and the one a subagent uses to report to it. All are
 * agent-only (never exported over MCP); the registry offers them by [ToolRegistry.Availability.subAgents] and
 * [ToolRegistry.Availability.subAgentChild].
 */
object SubAgentTools {
    /** Main-agent tools that may share a turn with an action (they start or steer work without touching the screen). */
    val FREE = setOf("spawn_subagent", "message_subagent", "list_subagents", "stop_subagent")
    val MAIN = FREE + "wait_subagents"
    const val CHILD = "message_parent"

    fun all(): Array<Tool> = arrayOf(SpawnSubAgentTool(), MessageSubAgentTool(), WaitSubAgentsTool(), ListSubAgentsTool(), StopSubAgentTool(), MessageParentTool())

    internal fun host(ctx: ToolContext): SubAgentHost =
        ctx.subAgents ?: throw ToolFailure("Subagents are not available in this task.")

    internal fun reportsText(host: SubAgentHost): String =
        host.takeReports().takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "\n\nReports:\n").orEmpty()
}

private abstract class SubAgentTool : Tool {
    override val targets: Set<TargetKind> = emptySet()
    override val agentOnly: Boolean get() = true
}

private class SpawnSubAgentTool : SubAgentTool() {
    override val name = "spawn_subagent"
    override val description = "Start a subagent that works on one part of the request in parallel with you and reports its result. " +
        "It does not see this conversation: the task must be complete and self-contained. Returns its id."
    override val schema: JSONObject = Schema.obj(
        "name" to Schema.str("Short role name shown to the user, e.g. \"Flight search\" (max ${SubAgentManager.NAME_MAX} characters)"),
        "task" to Schema.str("The complete task with every detail the subagent needs, and what its result must contain"),
        "screen" to Schema.enum("none for no screen, shared to take turns, own for a separate per-app screen", "none", "shared", "own"),
        "model" to Schema.str("Optional configured model ID for this subagent"),
        "provider" to Schema.str("Optional provider already configured with an API key"),
        "max_actions" to Schema.int("Optional action budget for the subagent (default: half of yours)"),
        required = listOf("name", "task"),
    )

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val host = SubAgentTools.host(ctx)
        val v = try {
            host.spawn(args.string("name"), args.string("task"), parseSubAgentScreen(args.json.opt("screen")),
                args.optInt("max_actions"), args.optString("model"), args.optString("provider"))
        } catch (e: IllegalArgumentException) {
            return ToolResult.error("Not started: ${e.message}")
        }
        return ToolResult("Started subagent ${v.id} “${v.name}”${if (v.screen) " with a ${v.screenKind.name.lowercase()} screen" else ""}. " +
            "It works in parallel; collect its result with wait_subagents.", data = JSONObject().put("id", v.id))
    }
}

private class MessageSubAgentTool : SubAgentTool() {
    override val name = "message_subagent"
    override val description = "Send a running subagent one more instruction; it reads it before its next step."
    override val schema: JSONObject = Schema.obj(
        "id" to Schema.str("Subagent id (e.g. a1) or name"),
        "text" to Schema.str("The instruction"),
        required = listOf("id", "text"),
    )

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val host = SubAgentTools.host(ctx)
        val id = args.string("id")
        val v = host.find(id) ?: return ToolResult.error("No subagent “$id”. ${ListSubAgentsTool.summary(host)}")
        return if (host.message(v.id, args.string("text"))) ToolResult("Sent to ${v.id} “${v.name}”.")
        else ToolResult.error("${v.id} “${v.name}” already ${SubAgentManager.statusWord(v.status)}: start a new subagent instead.")
    }
}

private class WaitSubAgentsTool : SubAgentTool() {
    override val name = "wait_subagents"
    override val description = "Wait until subagents finish (all, or the given ids) and get their results and messages. " +
        "Returns early at the timeout with their current status."
    override val schema: JSONObject = Schema.obj(
        "ids" to Schema.arr("Subagent ids or names; empty or omitted: all", Schema.str("id")),
        "timeout_s" to Schema.int("How long to wait at most, in seconds (default $DEFAULT_S, max $MAX_S)"),
    )

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val host = SubAgentTools.host(ctx)
        if (host.views().isEmpty()) return ToolResult.error("No subagents were started.")
        val secs = (args.optInt("timeout_s") ?: DEFAULT_S).coerceIn(1, MAX_S)
        val views = try { host.await(args.stringList("ids"), secs * 1000L) } catch (e: IllegalArgumentException) {
            return ToolResult.error("${e.message}. ${ListSubAgentsTool.summary(host)}")
        }
        val open = views.count { !it.status.finished }
        val head = if (open == 0) "All ${views.size} finished." else "$open still working after ${secs}s (wait again, or stop them)."
        return ToolResult(head + "\n" + views.joinToString("\n") { SubAgentManager.describe(it) } + SubAgentTools.reportsText(host))
    }

    companion object { const val DEFAULT_S = 120; const val MAX_S = 600 }
}

private class ListSubAgentsTool : SubAgentTool() {
    override val name = "list_subagents"
    override val description = "Show every subagent of this task: status, actions, latest step or result."
    override val schema: JSONObject = Schema.obj()

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult = ToolResult(summary(SubAgentTools.host(ctx)))

    companion object {
        fun summary(host: SubAgentHost): String = host.views().takeIf { it.isNotEmpty() }
            ?.joinToString("\n", prefix = "Subagents:\n") { SubAgentManager.describe(it) } ?: "No subagents were started."
    }
}

private class StopSubAgentTool : SubAgentTool() {
    override val name = "stop_subagent"
    override val description = "Stop a running subagent (its partial work stays as it is)."
    override val schema: JSONObject = Schema.obj("id" to Schema.str("Subagent id or name"), required = listOf("id"))

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val host = SubAgentTools.host(ctx)
        val id = args.string("id")
        val v = host.find(id) ?: return ToolResult.error("No subagent “$id”. ${ListSubAgentsTool.summary(host)}")
        return if (host.stop(v.id)) ToolResult("Stopping ${v.id} “${v.name}”.")
        else ToolResult("${v.id} “${v.name}” already ${SubAgentManager.statusWord(v.status)}.")
    }
}

private class MessageParentTool : SubAgentTool() {
    override val name = SubAgentTools.CHILD
    override val description = "Send the main agent a short message before you are done (a finding it needs now, a blocker). " +
        "Your final result goes in finish, not here."
    override val schema: JSONObject = Schema.obj("text" to Schema.str("The message"), required = listOf("text"))

    override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
        val link = ctx.parentLink ?: throw ToolFailure("Only a subagent can message its main agent.")
        link.send(args.string("text"))
        return ToolResult("Sent to the main agent.")
    }
}

internal fun parseSubAgentScreen(raw: Any?): SubAgentScreen = when (val value = (raw as? String)?.trim()?.lowercase() ?: raw) {
    null, JSONObject.NULL, false, "none", "false", "no", "0" -> SubAgentScreen.NONE
    true, "shared", "true", "yes", "1" -> SubAgentScreen.SHARED
    "own" -> SubAgentScreen.OWN
    is Number -> if (value.toInt() == 0) SubAgentScreen.NONE else SubAgentScreen.SHARED
    else -> throw IllegalArgumentException("screen must be none, shared or own")
}
