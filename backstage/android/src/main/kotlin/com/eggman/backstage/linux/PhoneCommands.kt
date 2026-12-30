package com.eggman.backstage.linux

import com.eggman.backstage.agent.AgentLoop
import com.eggman.backstage.agent.PeekableContext
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.HiddenScreensTool
import com.eggman.backstage.tools.Observe
import com.eggman.backstage.tools.SensitiveActionGuard
import com.eggman.backstage.tools.SubAgentTools
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolRegistry
import com.eggman.backstage.tools.ToolResult
import com.eggman.backstage.tools.parseTarget
import kotlinx.coroutines.CoroutineScope
import org.json.JSONObject

/** The tools of one agent for the "phone" program in its Linux commands ([ToolContext.phoneTools]). */
interface PhoneTools {
    /** Lives as long as the agent's task: nothing can be called after it. */
    val scope: CoroutineScope
    val tools: List<Tool>
    /** Calls [name] in [ctx], the context of the Linux command, with the task's approvals and limits. */
    suspend fun call(ctx: ToolContext, name: String, args: JSONObject): ToolResult
    /** Whether a background job may call them. From then on screen calls of the job and the agent take turns. */
    fun shareWithJobs(): Boolean
}

/**
 * [PhoneTools] of a task: what the agent itself may use, without the tools that would start Linux, OMP or subagents or
 * talk for the agent. A call passes the same checks as one of the agent: the question before a tap that sends, pays or
 * deletes ([guard]), the action limit ([takeAction]), the turn on a shared screen and [ToolRegistry.execute].
 */
class TaskPhoneTools(
    override val scope: CoroutineScope,
    private val registry: ToolRegistry,
    private val availability: ToolRegistry.Availability,
    private val guard: SensitiveActionGuard,
    private val takeAction: () -> Boolean = { true },
    /** Before each call: waits while the task is paused, and shows the call to the user. */
    private val beforeCall: suspend (name: String, args: JSONObject) -> Unit = { _, _ -> },
    private val share: () -> Boolean = { false },
) : PhoneTools {
    private val seen = java.util.WeakHashMap<Executor, Any?>()

    override val tools: List<Tool> get() = registry.forAgent(availability).filter(::callable)
    override fun shareWithJobs() = share()

    override suspend fun call(ctx: ToolContext, name: String, args: JSONObject): ToolResult {
        val tool = tools.firstOrNull { it.name == name }
            ?: return ToolResult.error("There is no phone function “$name” in this task. phone list shows them.")
        beforeCall(name, args)
        if (tool.mutating && !takeAction()) return ToolResult.error("Not done: the action limit of this task is used up.")
        val screen = tool.targets.isNotEmpty() || name in AgentLoop.TURN_ALWAYS
        val turns = if (screen && name !in AgentLoop.TURN_FREE) ctx.screenTurns else null
        return turns?.turn { onScreen(ctx, tool, args, shared = true) } ?: onScreen(ctx, tool, args, shared = false)
    }

    private suspend fun onScreen(ctx: ToolContext, tool: Tool, args: JSONObject, shared: Boolean): ToolResult {
        val before = if (tool.targets.isEmpty()) null else peek(ctx, args)
        val byElement = args.has("index") || args.has("nid") || args.has("x")
        if (shared && before != null && byElement && (before.lastScreen == null || synchronized(seen) { seen[before] } !== before.lastScreen)) {
            return ToolResult.error("Not done: the screen was used by someone else since this command looked at it. Call get_screen again, then act.")
        }
        if (tool.mutating && !tool.irreversible) question(tool.name, args, before)?.let { question ->
            if (ctx.hooks?.confirm(question) != true) return ToolResult.error("$REFUSED “$question”. Do not retry it unless the user asks again.")
        }
        // A script gets every listing in full: it cannot put changes together like a conversation can.
        before?.let(Observe::invalidate)
        val result = registry.execute(ctx, tool.name, args)
        if (tool.targets.isNotEmpty() || tool.name in AgentLoop.TURN_ALWAYS) peek(ctx, args)?.let { exec ->
            Observe.invalidate(exec)
            synchronized(seen) { seen[exec] = exec.lastScreen }
        }
        return result
    }

    private fun peek(ctx: ToolContext, args: JSONObject): Executor? {
        val target = parseTarget(args.optString("screen", "").ifEmpty { args.optString("target", "") }) ?: ctx.currentTarget ?: return null
        return (ctx as? PeekableContext)?.peek(target)
    }

    private fun question(name: String, args: JSONObject, exec: Executor?): String? {
        val screen = exec?.lastScreen
        val element = when {
            screen == null -> null
            args.has("index") -> args.opt("index")?.toString()?.trim('[', ']', ' ')?.toDoubleOrNull()?.let { screen.element(it.toInt()) }
            args.has("nid") -> screen.elements.firstOrNull { it.nid == args.optString("nid") }
            args.has("x") && args.has("y") && args.optString("space") != "image" -> {
                val x = args.optDouble("x").takeUnless { it.isNaN() }?.toInt() ?: -1
                val y = args.optDouble("y").takeUnless { it.isNaN() }?.toInt() ?: -1
                screen.elements.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.area }
            }
            else -> null
        }
        val field = element ?: screen?.elements?.firstOrNull { it.editable && "focused" in it.traits }
        return guard.approvalQuestion(0, name, element?.let { it.label.ifBlank { it.description } }, Args(args).bool("submit", false),
            field?.let { "${it.label} ${it.hint} ${it.resourceId}" }, args.optString("text").ifEmpty { null }, screen?.foregroundPackage)
    }

    companion object {
        const val REFUSED = "Not done: the user did not approve"

        fun callable(tool: Tool): Boolean = !tool.agentOnly && !tool.name.startsWith("linux_") && !tool.name.startsWith("omp_") &&
            tool.name !in SubAgentTools.MAIN && tool.name != SubAgentTools.CHILD && tool.name != HiddenScreensTool.NAME
    }
}
