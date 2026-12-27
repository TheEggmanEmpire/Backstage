package com.eggman.backstage.routines

import android.content.Context
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.agent.PeekableContext
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.TaskHandle
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.exec.ScreenState
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.exec.TargetResolver
import com.eggman.backstage.exec.UiElement
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.DeviceControlTools
import com.eggman.backstage.tools.Observe
import com.eggman.backstage.tools.Schema
import com.eggman.backstage.tools.Tool
import com.eggman.backstage.tools.ToolArgumentException
import com.eggman.backstage.tools.ToolContext
import com.eggman.backstage.tools.ToolResult
import com.eggman.backstage.tools.TypeTextTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Trusted task metadata follows native and OMP tool calls, including individual sequence actions. */
class RoutineTask(
    val id: String,
    val source: Source,
    val ruleInstruction: String? = null,
    val beforeStep: suspend () -> Unit = {},
) : AbstractCoroutineContextElement(Key) {
    private val replayed = mutableSetOf<String>()

    @Synchronized
    internal fun claimReplay(id: String) = replayed.add(id)

    companion object Key : CoroutineContext.Key<RoutineTask>
}

data class RoutineRunRequest(val id: String, val values: Map<String, String> = emptyMap())

data class RoutineLaunch(val task: TaskHandle, val result: Deferred<RoutineResult>)

internal object RoutineSourcePolicy {
    fun refusal(task: RoutineTask?, name: String): String? = when {
        task == null || TargetResolver.isRemote(task.source) -> "Routine changes and replay require a local agent task."
        task.source == Source.RULE && !namesRoutine(task.ruleInstruction, name) ->
            "This notification rule does not name that routine in its instruction."
        else -> null
    }

    private fun namesRoutine(instruction: String?, name: String): Boolean {
        if (instruction.isNullOrBlank() || name.isBlank()) return false
        val namePattern = Regex.escape(name)
        // "Run Morning", "run the routine Morning." or, in any language, the word routine followed by the name.
        val explicit = Regex(
            "(?<![\\p{L}\\p{N}_])(?:(?:run|replay|save|record)\\s+(?:the\\s+)?(?:routine\\s+)?|routine\\s+)" +
                "(?:\"$namePattern\"|“$namePattern”|„$namePattern“|«$namePattern»|'$namePattern'|$namePattern(?=\\s*(?:[.!?,;:\\n]|$)))",
            RegexOption.IGNORE_CASE,
        )
        return explicit.containsMatchIn(instruction)
    }
}

object RoutineTools {
    val recorder = RoutineRecorder()
    @Volatile var submitFromUi: ((RoutineRunRequest) -> RoutineLaunch)? = null
    @Volatile private var backingStore: RoutineStore? = null

    fun install(context: Context) { store(context) }

    internal fun install(store: RoutineStore?) { backingStore = store }

    fun store(context: Context): RoutineStore = synchronized(this) {
        backingStore ?: PreferenceRoutineStore(context.applicationContext).also { backingStore = it }
    }

    fun find(id: String): Routine? = backingStore?.list()?.firstOrNull { it.id == id }

    fun all(): Array<Tool> = arrayOf(Save(), ListRoutines(), Run())

    /** The shared registry calls this around actual device dispatch, including each action in a sequence. */
    suspend fun track(ctx: ToolContext, tool: Tool, args: Args, run: suspend (ToolContext) -> ToolResult): ToolResult {
        val task = currentCoroutineContext()[RoutineTask] ?: return run(ctx)
        val name = tool.name
        val device = name in WAIT_TOOLS || name in NON_SCREEN_DEVICE_TOOLS || tool.mutating &&
            (tool.targets.isNotEmpty() || name in DeviceControlTools.capabilityOf)
        if (!device || name in UNRECORDED) return run(ctx)
        if (ctx.parentLink != null) {
            // Subagents work side by side: their interleaved steps are no sequence that could be replayed.
            recorder.unavailable(task.id, "A subagent used the device in this task, so its steps cannot be saved as a routine.")
            return run(ctx)
        }
        var actual: Executor? = null
        var before: ScreenState? = null
        var selected: UiElement? = null
        val context = object : ToolContext by ctx, PeekableContext {
            override fun peek(kind: TargetKind): Executor? = (ctx as? PeekableContext)?.peek(kind)

            override suspend fun executor(kind: TargetKind?): Executor = watched(ctx.executor(kind))
            override suspend fun launchExecutor(kind: TargetKind?, packageName: String?): Executor =
                watched(ctx.launchExecutor(kind, packageName))

            private suspend fun watched(exec: Executor): Executor = exec.also {
                if (actual == null) {
                    actual = exec
                    before = exec.lastScreen ?: readScreen(exec)
                    val view = before
                    selected = args.optInt("index")?.let { view?.element(it) }
                        ?: args.optString("nid")?.let { id -> view?.elements?.firstOrNull { it.nid == id } }
                    if ((name == "type_text" && !args.has("index")) || name == "press_key") {
                        selected = readScreen(exec)?.elements?.singleOrNull { it.editable && "focused" in it.traits }
                    }
                }
            }
        }
        val result = run(context)
        if (result.isError) return result
        val exec = actual
        val target = exec?.kind ?: ctx.currentTarget
        if (target == null) {
            recorder.unavailable(task.id, "A recorded device action has no screen.")
            return result
        }
        val after = exec?.lastScreen
        val sourceView = before
        val element = selected
        val snapshot = if (sourceView != null && element != null && exec != null) {
            val raw = RoutineElement.from(sourceView, element)
            raw.copy(text = Observe.redactText(exec, raw.text, ctx), description = Observe.redactText(exec, raw.description, ctx),
                resourceId = Observe.redactText(exec, raw.resourceId, ctx))
        } else null
        // The tool replaces secret arguments with a redaction marker. Mask known secrets before any other payload reaches the recorder.
        val safeArgs = JSONObject().apply {
            args.json.keys().forEach { key ->
                val value = args.json.get(key)
                if (key != "reason") put(key, if (value is String && exec != null) Observe.redactText(exec, value, ctx) else value)
            }
        }
        if (name == "type_text") {
            if ((safeArgs.opt("text") as? String)?.contains("••••") == true) safeArgs.put("secret", true)
            if ("(enter failed)" in result.text.lineSequence().firstOrNull().orEmpty()) safeArgs.remove("submit")
        }
        try {
            recorder.record(task.id, name, safeArgs, target, snapshot, sourceView?.let(RoutineMatcher::foreground).orEmpty(),
                after?.let(RoutineMatcher::foreground).orEmpty(), secretField = element?.let {
                    TypeTextTool.requiresSecret(it) || it.editable && RoutinePrivacy.privateField(it.description, it.hint, it.resourceId)
                } == true ||
                    name == "type_text" && element?.editable != true)
        } catch (_: IllegalArgumentException) {
            recorder.unavailable(task.id, "An action could not be represented in this routine.")
        }
        return result
    }

    private suspend fun readScreen(exec: Executor): ScreenState? = try {
        exec.observe().first
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        null
    }

    private abstract class RoutineTool : Tool {
        final override val agentOnly = true
        final override val targets = emptySet<TargetKind>()

        suspend fun task() = currentCoroutineContext()[RoutineTask]
        fun store() = backingStore ?: throw ToolArgumentException("Routine storage is unavailable.")
    }

    private class Save : RoutineTool() {
        override val name = "save_routine"
        override val description = "Save the successful device steps of this task, or of the last finished one, as a reusable routine. Ask the user to approve the exact steps. " +
            "Optional blanks replace matching example text in typing or URL query values."
        override val schema = Schema.obj(
            "name" to Schema.str("Routine name"),
            "blanks" to Schema.arr("Reusable values and their recorded examples", Schema.obj(
                "name" to Schema.str("Blank name such as contact or time"),
                "default" to Schema.str("An example value from the recording, or empty if the recorded step already uses {name}"),
                required = listOf("name"),
            )),
            required = listOf("name"),
        )

        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val name = args.string("name").trim()
            val task = task()
            RoutineSourcePolicy.refusal(task, name)?.let { return ToolResult.error(it) }
            val hooks = ctx.hooks ?: return ToolResult.error("Only a local agent task can ask to save a routine.")
            if (ctx.parentLink != null) return ToolResult.error("Only the main task can save a routine.")
            if (name.length !in 1..120 || name.any(Char::isISOControl) || RoutinePrivacy.sensitive(name)) {
                return ToolResult.error("Use a routine name of 1 to 120 characters without private values.")
            }
            val id = checkNotNull(task).id
            // "Save that as a routine" is usually a follow-up task without device steps of its own.
            val trace = recorder.trace(id) ?: recorder.issue(id)?.let { return ToolResult.error(it) } ?: recorder.lastSuccessful
                ?: return ToolResult.error("There are no successful device steps to save.")
            RoutinePlayer.blockedTarget(trace.target, PLAY_DISTRIBUTION)?.let { return ToolResult.error(it) }
            val blanks = args.optArray("blanks")?.let { array ->
                if (array.length() > MAX_BLANKS) return ToolResult.error("Use at most $MAX_BLANKS blanks.")
                List(array.length()) { index ->
                    val value = array.optJSONObject(index) ?: throw ToolArgumentException("Each blank needs a name.")
                    RoutineBlank(value.optString("name"), value.optString("default"))
                }
            }.orEmpty()
            // A secret registered during the task may also appear in an earlier step, a name, or an example value.
            val exec = (ctx as? PeekableContext)?.peek(trace.target)
            fun masked(value: String) = exec != null && Observe.redactText(exec, value, ctx) != value
            if (masked(name) || blanks.any { masked(it.name) || masked(it.default) } || trace.steps.any { masked(it.description(revealValues = true)) }) {
                return ToolResult.error("The steps contain a secret that was entered in this task, so they cannot be saved.")
            }
            val steps = try {
                RoutineValues.template(trace.steps, blanks)
            } catch (failure: IllegalArgumentException) {
                return ToolResult.error(failure.message ?: "Invalid routine blanks.")
            }
            val store = store()
            if (store.list().any { it.name.equals(name, true) }) return ToolResult.error("A routine with that name already exists.")
            val routine = Routine(UUID.randomUUID().toString(), name, trace.target, steps, blanks, task.source.name)
            val confirmation = buildString {
                appendLine("Save “$name” for the ${trace.target.label} screen?")
                steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.description(revealValues = true)}") }
                for (blank in blanks) appendLine("{${blank.name}} = ${blank.default.ifBlank { "ask when run" }}")
            }
            if (confirmation.length > MAX_CONFIRMATION) {
                return ToolResult.error("The step list is too long to be shown for approval. Save a shorter task.")
            }
            if (!hooks.confirmAlways(confirmation)) return ToolResult.error("Saving the routine was declined.")
            return try {
                store.save(routine)
                ToolResult("Saved routine “$name” with ${steps.size} steps.")
            } catch (failure: IllegalArgumentException) {
                ToolResult.error(failure.message ?: "Could not save the routine.")
            }
        }
    }

    private class ListRoutines : RoutineTool() {
        override val name = "list_routines"
        override val description = "List saved routines, their screens, step counts, and required blank names."
        override val schema = Schema.obj()

        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val routines = store().list()
            return ToolResult(if (routines.isEmpty()) "No routines saved." else routines.joinToString("\n") { routine ->
                val blanks = routine.blanks.joinToString { "{${it.name}}" }
                "${routine.name} (${routine.target.label}, ${routine.steps.size} steps)" +
                    if (blanks.isEmpty()) "" else " — $blanks"
            })
        }
    }

    private class Run : RoutineTool() {
        override val name = "run_routine"
        override val description = "Replay a saved routine by name on its recorded screen. Use its returned handoff prompt only after the user chooses to let the agent finish."
        override val schema = Schema.obj(
            "name" to Schema.str("Exact routine name"),
            "values" to JSONObject().put("type", "object").put("additionalProperties", Schema.str("Text for the corresponding blank")),
            required = listOf("name"),
        )
        override val mutating = true

        override suspend fun run(ctx: ToolContext, args: Args): ToolResult {
            val requested = args.string("name").trim()
            val task = task()
            RoutineSourcePolicy.refusal(task, requested)?.let { return ToolResult.error(it) }
            val hooks = ctx.hooks ?: return ToolResult.error("Only a local agent task can ask to replay this routine.")
            if (ctx.parentLink != null) return ToolResult.error("Only the main task can run a routine.")
            val routine = store().list().firstOrNull { it.name.equals(requested, true) }
                ?: return ToolResult.error("No saved routine has that name.")
            val values = args.json.optJSONObject("values")
            if (args.has("values") && values == null) return ToolResult.error("Routine values must be an object.")
            val input = values?.keys()?.asSequence()?.associateWith { key ->
                values.opt(key) as? String ?: throw ToolArgumentException("Each routine value must be text.")
            }.orEmpty()
            try {
                RoutineValues.fill(routine, input)
            } catch (failure: IllegalArgumentException) {
                return ToolResult.error(failure.message ?: "Invalid routine values.")
            }
            if (!checkNotNull(task).claimReplay(routine.id)) {
                return ToolResult.error("That routine already ran or stopped in this task. Check what happened before continuing.")
            }
            val player = RoutinePlayer({ ctx.launchExecutor(it, routine.startApp(ctx.services::linkApp)) }, hooks::confirmAlways,
                beforeStep = { _, _ -> checkNotNull(task).beforeStep() }, playDistribution = PLAY_DISTRIBUTION,
                launchScreen = { ctx.launchExecutor(routine.target, it.opens(ctx.services::linkApp)) }, undoLaunch = { ctx.undoLaunch() })
            val execute: suspend () -> RoutineResult = { player.playInTask(routine, input) }
            val result = ctx.screenTurns?.turn(block = execute) ?: execute()
            if (result is RoutineResult.Stopped) {
                val prompt = result.agentPrompt ?: return ToolResult.error(result.summary)
                recorder.unavailable(checkNotNull(task).id, "Replay stopped before completing the device steps.")
                if (result.declined) return ToolResult.error(result.summary)
                if (!hooks.confirmAlways("${result.summary}\nLet the agent finish from here?")) return ToolResult.error(result.summary)
                return ToolResult("${result.summary}\n\n$prompt", data = JSONObject().put("agentPrompt", prompt))
            }
            recorder.unavailable(checkNotNull(task).id, "A routine replay is already saved.")
            return ToolResult(result.summary)
        }
    }

    private val WAIT_TOOLS = setOf("wait", "await_screen_change")
    private val NON_SCREEN_DEVICE_TOOLS = setOf("sms_send", "phone_call", "window_control", "clipboard_set",
        "set_alarm", "set_timer", "cancel_alarm", "create_calendar_event", "modify_calendar_event", "delete_calendar_event",
        "adb_command", "run_skill_script", "pending_user_action")
    /** Replay opens the routine's own screen, and a sequence is recorded through its single actions. */
    private val UNRECORDED = setOf("run_routine", "act_sequence", "desktop_start", "desktop_presentation", "switch_screen", "show_on_phone")
    /** The longest text the approval question shows in full. */
    private const val MAX_CONFIRMATION = 4_000
}
