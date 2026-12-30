package com.eggman.backstage.agent

import com.eggman.backstage.agent.api.PlanStep
import com.eggman.backstage.agent.api.SubAgentScreen
import com.eggman.backstage.agent.api.SubAgentStatus
import com.eggman.backstage.llm.ProviderConfig
import com.eggman.backstage.agent.api.SubAgentView
import com.eggman.backstage.cursor.AgentCursor
import com.eggman.backstage.cursor.CursorOwner
import com.eggman.backstage.exec.Executor
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.tools.ToolContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** What the main agent of a task can do with its subagents (spawn_subagent and the other subagent tools). */
interface SubAgentHost {
    /** Starts a subagent; throws [IllegalArgumentException] with a readable reason when it cannot start. */
    fun spawn(name: String, task: String, screen: Boolean, maxActions: Int?): SubAgentView
    suspend fun spawn(
        name: String, task: String, screen: SubAgentScreen, maxActions: Int?,
        model: String? = null, provider: String? = null,
    ): SubAgentView {
        require(screen != SubAgentScreen.OWN) { "A private per-app screen is unavailable." }
        require(model == null && provider == null) { "Model selection is unavailable for subagents." }
        return spawn(name, task, screen == SubAgentScreen.SHARED, maxActions)
    }

    /** Queues [text] for the subagent's next step; false when it is unknown or already finished. */
    fun message(id: String, text: String): Boolean
    /** Waits until all of [ids] (empty: all) finished or [timeoutMs] passed; their results count as delivered. */
    suspend fun await(ids: List<String>, timeoutMs: Long): List<SubAgentView>
    fun stop(id: String): Boolean
    fun views(): List<SubAgentView>
    /** Resolves a subagent by id or (case-insensitive) name. */
    fun find(idOrName: String): SubAgentView?
    /** Messages from subagents and results not yet handed to the main agent; each is handed over once. */
    fun takeReports(): List<String>
}

/** A subagent's line to the agent that started it (message_parent). */
interface ParentLink {
    val id: String
    val name: String
    fun send(text: String)
}

/**
 * Turns on the shared screen: one agent acts (and reads the screen it acts on) at a time, in arrival order, so the
 * main agent and its screen subagents never inject input into each other's gestures. [onWait] reports a wait.
 */
class ScreenTurns {
    private val mutex = Mutex()

    suspend fun <T> turn(onWait: (Boolean) -> Unit = {}, block: suspend () -> T): T {
        if (!mutex.tryLock()) {
            onWait(true)
            try { mutex.lock() } finally { onWait(false) }
        }
        try { return block() } finally { mutex.unlock() }
    }
}

/** The user's action limit for a whole task: the main agent and every subagent take from the same [limit]. */
class TaskBudget(val limit: Int) {
    private val taken = java.util.concurrent.atomic.AtomicInteger()
    val used: Int get() = taken.get()

    /** Takes one action; false (nothing taken) when the limit is reached. */
    fun tryTake(): Boolean {
        while (true) {
            val n = taken.get()
            if (n >= limit) return false
            if (taken.compareAndSet(n, n + 1)) return true
        }
    }
}

/** One running or finished subagent; its loop reports into it ([SubAgentManager] owns the lock). */
class SubAgentRun internal constructor(
    val id: String,
    val name: String,
    val color: Int,
    val task: String,
    val screenKind: SubAgentScreen,
    val maxActions: Int,
    private val manager: SubAgentManager,
) {
    val owner = CursorOwner(id, color, name)
    val screenOwner = if (screenKind == SubAgentScreen.OWN) java.util.UUID.randomUUID().toString() else null
    val screen: Boolean get() = screenKind != SubAgentScreen.NONE
    internal var providerConfig: ProviderConfig? = null
    internal var model: String? = null
    private val modelUsage = linkedMapOf<String, com.eggman.backstage.llm.Usage>()

    fun recordUsage(model: String, usage: com.eggman.backstage.llm.Usage) = manager.update(this) {
        modelUsage[model] = (modelUsage[model] ?: com.eggman.backstage.llm.Usage()) + usage
        this.model = model
    }
    internal var status = SubAgentStatus.RUNNING
    internal var actions = 0
    internal var lastAction: String? = null
    internal var result: String? = null
    internal val log = ArrayDeque<String>()
    internal val inbox = ArrayDeque<String>()
    internal var delivered = false
    internal var job: Job? = null

    internal fun logUsage() {
        modelUsage.forEach { (model, usage) -> line("$model · ${usage.inputTokens} input tokens · ${usage.outputTokens} output tokens") }
    }

    /** Instructions from the main agent not yet read (the subagent's next step reads them). */
    fun takeInbox(): List<String> = manager.locked { inbox.toList().also { inbox.clear() } }

    /** One step line (a tool call) shown in the chat. */
    fun action(desc: String, counts: Boolean) = manager.update(this) {
        if (counts) actions++
        lastAction = desc
        line("${log.size + 1}. $desc")
    }

    /** A line without a step: what the subagent says, a failed step, a message. */
    fun note(text: String) = manager.update(this) { line(text) }

    /** Waits for its turn on the shared screen (true) or got it (false). */
    fun waiting(on: Boolean) = manager.update(this) {
        if (!status.finished) status = if (on) SubAgentStatus.WAITING else SubAgentStatus.RUNNING
    }

    /** Waits for the user's answer (true) or got it (false). */
    fun asking(on: Boolean) = manager.update(this) {
        if (!status.finished) status = if (on) SubAgentStatus.ASKING else SubAgentStatus.RUNNING
    }

    internal fun line(text: String) {
        log.addLast(text.replace(Regex("\\s+"), " ").trim().take(LINE_MAX))
        while (log.size > SubAgentView.LOG_MAX) log.removeFirst()
    }

    internal fun view() = SubAgentView(id, name, color, task, status, screen, actions, lastAction, result, log.toList(), screenKind, screenOwner, model, modelUsage.toMap())

    companion object { const val LINE_MAX = 240 }
}

/**
 * The subagents of one task. Each runs its own agent loop ([run]) as a child of [scope] (cancelled with the task),
 * with its own conversation, action budget and cursor colour. At most [maxRunning] run at once, [maxTotal] per task.
 */
class SubAgentManager(
    private val scope: CoroutineScope,
    private val defaultMaxActions: Int,
    private val run: suspend (SubAgentRun) -> LoopOutcome,
    private val onChange: () -> Unit = {},
    private val maxRunning: Int = MAX_RUNNING,
    private val maxTotal: Int = MAX_TOTAL,
    private val openOwnScreen: suspend (String) -> Unit = { error("A private per-app screen is unavailable.") },
    private val releaseOwnScreen: suspend (String) -> Unit = {},
    private val selectModel: (String?, String?) -> ProviderConfig? = { model, provider ->
        require(model == null && provider == null) { "Model selection is unavailable for subagents." }
        null
    },
) : SubAgentHost {
    private val lock = Any()
    private val runs = ArrayList<SubAgentRun>()
    private val reports = ArrayDeque<String>()

    internal fun <T> locked(block: () -> T): T = synchronized(lock, block)

    internal fun update(r: SubAgentRun, block: SubAgentRun.() -> Unit) {
        synchronized(lock) { r.block() }
        onChange()
    }

    override fun spawn(name: String, task: String, screen: Boolean, maxActions: Int?): SubAgentView =
        start(reserve(name, task, if (screen) SubAgentScreen.SHARED else SubAgentScreen.NONE, maxActions))

    override suspend fun spawn(
        name: String, task: String, screen: SubAgentScreen, maxActions: Int?, model: String?, provider: String?,
    ): SubAgentView {
        val config = selectModel(model, provider)
        val r = reserve(name, task, screen, maxActions)
        r.providerConfig = config
        r.model = config?.model
        try {
            r.screenOwner?.let { openOwnScreen(it) }
            return start(r)
        } catch (t: Exception) {
            synchronized(lock) { runs.remove(r) }
            withContext(NonCancellable) { r.screenOwner?.let { releaseOwnScreen(it) } }
            if (t is CancellationException) throw t
            throw IllegalArgumentException(t.message ?: "Could not start the subagent.")
        }
    }

    private fun reserve(name: String, task: String, screen: SubAgentScreen, maxActions: Int?): SubAgentRun {
        val t = task.trim()
        require(t.isNotEmpty()) { "task is empty: give the subagent a complete, self-contained task" }
        require(t.length <= MAX_TASK_CHARS) { "task is longer than $MAX_TASK_CHARS characters" }
        return synchronized(lock) {
            require(runs.count { !it.status.finished } < maxRunning) {
                "$maxRunning subagents are already running: wait for one (wait_subagents) or stop one first"
            }
            require(runs.size < maxTotal) { "this task already started $maxTotal subagents, the most one task may start" }
            val n = runs.size + 1
            val clean = name.replace(Regex("\\s+"), " ").trim().take(NAME_MAX).ifEmpty { "Helper $n" }
            require(runs.none { it.name.equals(clean, true) }) { "a subagent named “$clean” already exists: choose another name" }
            val budget = (maxActions ?: defaultMaxActions).coerceIn(1, defaultMaxActions.coerceAtLeast(1) * 2)
            SubAgentRun("a$n", clean, PALETTE[(n - 1) % PALETTE.size], t, screen, budget, this).also { runs += it }
        }
    }

    private fun start(r: SubAgentRun): SubAgentView {
        locked { r.line("Started: ${r.task.replace(Regex("\\s+"), " ").take(160)}") }
        // ATOMIC: a subagent stopped before it started still runs its finally and records how it ended.
        r.job = scope.launch(r.owner, start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            var outcome: LoopOutcome? = null
            var failure: String? = null
            try {
                outcome = run(r)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                failure = "Error: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                withContext(NonCancellable) {
                    r.screenOwner?.let { owner ->
                        runCatching { releaseOwnScreen(owner) }.onFailure { r.note("The per-app screen could not be closed.") }
                    }
                }
                AgentCursor.hide(r.owner)
                update(r) {
                    status = when {
                        outcome != null -> if (outcome!!.success) SubAgentStatus.SUCCEEDED else SubAgentStatus.FAILED
                        failure != null -> SubAgentStatus.FAILED
                        else -> SubAgentStatus.STOPPED
                    }
                    result = outcome?.summary ?: failure ?: result ?: "Stopped."
                    logUsage()
                    line("${if (status == SubAgentStatus.SUCCEEDED) "Done" else if (status == SubAgentStatus.STOPPED) "Stopped" else "Failed"}: ${result.orEmpty()}")
                }
            }
        }
        onChange()
        return locked { r.view() }
    }

    private fun get(idOrName: String): SubAgentRun? = synchronized(lock) {
        val key = idOrName.trim()
        runs.firstOrNull { it.id.equals(key, true) } ?: runs.firstOrNull { it.name.equals(key, true) }
    }

    override fun find(idOrName: String): SubAgentView? = get(idOrName)?.let { r -> locked { r.view() } }

    override fun message(id: String, text: String): Boolean {
        val r = get(id) ?: return false
        val t = text.trim().take(MAX_TASK_CHARS)
        if (t.isEmpty()) return false
        synchronized(lock) {
            if (r.status.finished) return false
            r.inbox.addLast(t)
            r.line("Main agent: $t")
        }
        onChange()
        return true
    }

    override suspend fun await(ids: List<String>, timeoutMs: Long): List<SubAgentView> {
        val targets = if (ids.isEmpty()) synchronized(lock) { runs.toList() } else ids.map { get(it) ?: throw IllegalArgumentException("no subagent “$it”") }
        withTimeoutOrNull(timeoutMs.coerceAtLeast(0)) { targets.forEach { it.job?.join() } }
        return synchronized(lock) {
            targets.map { r -> if (r.status.finished) r.delivered = true; r.view() }
        }
    }

    override fun stop(id: String): Boolean {
        val r = get(id) ?: return false
        val job = synchronized(lock) { if (r.status.finished) return false; r.job }
        job?.cancel(CancellationException("Stopped by the main agent"))
        return true
    }

    /** Stops every subagent and waits (briefly) until each has recorded how it ended. */
    suspend fun stopAll(reason: String = "the main task ended") {
        val jobs = synchronized(lock) { runs.filter { !it.status.finished }.mapNotNull { it.job } }
        jobs.forEach { it.cancel(CancellationException(reason)) }
        withTimeoutOrNull(STOP_WAIT_MS) { jobs.forEach { it.join() } }
    }

    override fun views(): List<SubAgentView> = synchronized(lock) { runs.map { it.view() } }

    val running: Boolean get() = synchronized(lock) { runs.any { !it.status.finished } }

    /** A subagent's message_parent. */
    internal fun fromChild(r: SubAgentRun, text: String) {
        val t = text.trim().take(MAX_TASK_CHARS)
        if (t.isEmpty()) return
        synchronized(lock) {
            reports.addLast("Message from subagent ${r.id} “${r.name}”: $t")
            r.line("To main agent: $t")
        }
        onChange()
    }

    fun link(r: SubAgentRun): ParentLink = object : ParentLink {
        override val id = r.id
        override val name = r.name
        override fun send(text: String) = fromChild(r, text)
    }

    override fun takeReports(): List<String> = synchronized(lock) {
        val out = reports.toMutableList().also { reports.clear() }
        runs.filter { it.status.finished && !it.delivered }.forEach { r ->
            r.delivered = true
            out += "Subagent ${r.id} “${r.name}” ${statusWord(r.status)}: ${r.result.orEmpty()}"
        }
        out
    }

    companion object {
        const val MAX_RUNNING = 4
        const val MAX_TOTAL = 8
        const val MAX_TASK_CHARS = 8_000
        const val NAME_MAX = 24
        const val STOP_WAIT_MS = 5_000L

        /** Subagent colours (ARGB): distinct from each other and from the main agent's cursor. */
        val PALETTE = listOf(
            0xFFE91E63.toInt(), 0xFF43A047.toInt(), 0xFFFB8C00.toInt(), 0xFF8E24AA.toInt(),
            0xFF00ACC1.toInt(), 0xFFFDD835.toInt(), 0xFF6D4C41.toInt(), 0xFF3949AB.toInt(),
        )

        fun statusWord(s: SubAgentStatus) = when (s) {
            SubAgentStatus.SUCCEEDED -> "finished"
            SubAgentStatus.FAILED -> "failed"
            SubAgentStatus.STOPPED -> "was stopped"
            SubAgentStatus.WAITING -> "is waiting for the screen"
            SubAgentStatus.ASKING -> "is waiting for the user's answer"
            SubAgentStatus.RUNNING -> "is working"
        }

        /** One line per subagent for the model: id, name, status, steps, and the result or the latest step. */
        fun describe(v: SubAgentView): String = buildString {
            append("${v.id} “${v.name}”: ${statusWord(v.status)}")
            append(" (${v.actions} actions")
            if (v.screen) append(", ${v.screenKind.name.lowercase()} screen")
            v.model?.let { append(", ").append(it) }
            append(")")
            if (v.status.finished) append("\nResult: ").append(v.result.orEmpty())
            else v.lastAction?.let { append(" · last: ").append(it) }
        }
    }
}

/**
 * A task's tool context with its subagent capabilities: the main agent gets [subAgents] (and [screenTurns] once a
 * subagent shares the screen); a subagent gets [parentLink] and the shared [screenTurns]. [taskOwner] is the main
 * agent's hooks for both, so secrets typed during the task stay masked for every agent of it.
 */
class SubAgentToolContext(
    private val base: ToolContext,
    override val taskOwner: Any?,
    override val subAgents: SubAgentHost? = null,
    override val parentLink: ParentLink? = null,
    private val turns: () -> ScreenTurns? = { null },
) : ToolContext by base, PeekableContext {
    override val screenTurns: ScreenTurns? get() = turns()
    override fun peek(kind: TargetKind): Executor? = (base as? PeekableContext)?.peek(kind)
}

/**
 * Lets the main agent and its subagents share one user channel: one question or approval at a time, each subagent's
 * prefixed with its name so the user knows who asks.
 */
class SharedUserChannel(private val base: UserChannel) {
    private val mutex = Mutex()

    private suspend fun <T> one(block: suspend () -> T): T { mutex.lock(); try { return block() } finally { mutex.unlock() } }

    val main: UserChannel = object : UserChannel {
        override suspend fun ask(question: String, choices: List<String>) = one { base.ask(question, choices) }
        override suspend fun confirm(action: String) = one { base.confirm(action) }
        override suspend fun confirmAlways(action: String) = one { base.confirmAlways(action) }
        override suspend fun confirmIrreversible(action: String) = one { base.confirmIrreversible(action) }
        override fun planChanged(steps: List<PlanStep>) = base.planChanged(steps)
    }

    fun forSubAgent(r: SubAgentRun): UserChannel = object : UserChannel {
        private fun tag(text: String) = "[${r.name}] $text"
        private suspend fun <T> asking(block: suspend () -> T): T {
            r.asking(true)
            try { return one(block) } finally { r.asking(false) }
        }
        override suspend fun ask(question: String, choices: List<String>) = asking { base.ask(tag(question), choices) }
        override suspend fun confirm(action: String) = asking { base.confirm(tag(action)) }
        override suspend fun confirmAlways(action: String) = asking { base.confirmAlways(tag(action)) }
        override suspend fun confirmIrreversible(action: String) = asking { base.confirmIrreversible(tag(action)) }
        override fun planChanged(steps: List<PlanStep>) = Unit
    }
}

/** What the main agent and its subagents are told about working together. */
object SubAgentPrompt {
    val MAIN = """
        ## Subagents
        For a request with parts that can run side by side (research several things, compare sources, draft text while
        you use the screen), start subagents with spawn_subagent. Each runs in parallel with its own conversation and
        reports back; they do not see this conversation, so give each a complete, self-contained task with everything it
        needs. Do simple or strictly sequential work yourself.
        - screen=none (default) for work without the device screen.
        - screen=own for independent app tasks that can run in parallel. Each subagent gets a separate per-app screen.
          Give them different apps. If a per-app screen is unavailable, choose shared when the task needs a screen.
        - screen=shared when the helper needs your current app state. Shared-screen subagents take turns with you.
        - All agents share this chat's files and Linux workspace: give parallel helpers different folders or files.
        - The default model comes from Settings. Supply model and optionally provider to use another configured model.
        - wait_subagents collects results (it also returns their messages); message_subagent sends one more instruction;
          list_subagents shows who does what; stop_subagent ends one. At most ${SubAgentManager.MAX_RUNNING} run at once.
        - Results and messages that arrive while you work are added to the conversation before your next step.
        - Before finish, wait for your subagents or stop them: finishing stops any that still run. Your final answer
          combines their results; the user also sees each subagent in the chat.
    """.trimIndent()

    fun child(r: SubAgentRun): String = buildString {
        append("## You are a subagent\n")
        append("You are subagent ${r.id} “${r.name}”, started by the main Backstage agent for one part of a larger request. ")
        append("Your task is the first user message; work only on it. You cannot start subagents. ")
        if (r.screenKind == SubAgentScreen.OWN) {
            append("You work on your own per-app screen and may act independently. ")
        } else if (r.screen) {
            append("You share the screen with the main agent and other subagents: you act in turns, so the screen may ")
            append("change between your looks. Look again before acting when in doubt, and stay in the app or window of your task. ")
        } else {
            append("You have no access to the device screen; use the other tools. ")
        }
        append("The chat's files and Linux workspace are shared with the main agent and other subagents: work in a subfolder of your own and name the files that matter in your result. ")
        append("Use message_parent only for something the main agent needs before you are done. ")
        append("End with finish and a complete, self-contained result: the main agent sees only that summary.")
    }
}
