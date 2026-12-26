package com.eggman.backstage.rules

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import com.eggman.backstage.agent.api.AgentController
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.notify.Notifications
import com.eggman.backstage.schedule.ScheduleRunPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class AutomationRules private constructor(internal val app: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val store = AutomationStore.get(app)
    private val guard = RuleGuard(store::ruleFires, store::saveRuleFires)
    private val queue = RuleQueue()
    private val latest = linkedMapOf<String, Snapshot>()
    private var nextRevision = 0L
    private var listener: RuleNotificationListener? = null
    private var originalReply: ActiveRun? = null
    @Volatile private var running = false
    /** A task started by a rule is running: what it reads must not contain one-time codes either. */
    internal val ruleTaskRunning: Boolean get() = running
    private val tick = Runnable { pump() }
    private var countdownWakeUntil = 0L
    private val countdownWakeLock by lazy {
        app.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "backstage:rule-countdown")
            ?.apply { setReferenceCounted(false) }
    }

    private data class Snapshot(
        val notification: RuleNotification, val revision: Long,
        val reply: RuleNotificationListener.Reply?, val active: Boolean = true,
    )

    private data class ActiveRun(val ruleRun: RuleRun, val request: TaskRequest)

    init {
        // Pending runs live in memory: cards of an earlier process have nothing left to start.
        Notifications.cancelStaleAutomation(app)
        SurfaceScope.launch(Dispatchers.Main) { store.changes.collect { pump() } }
        SurfaceScope.launch(Dispatchers.Main) { AgentAccess.state().collect { pump() } }
    }

    internal fun connected(service: RuleNotificationListener, active: List<StatusBarNotification>) {
        listener = service
        latest.clear()
        active.sortedBy { it.postTime }.forEach { sbn ->
            service.read(sbn)?.let {
                guard.observe(it, SystemClock.elapsedRealtime())
                remember(it, service.reply(sbn))
            }
        }
        store.changed()
    }

    internal fun disconnected(service: RuleNotificationListener) {
        if (listener !== service) return
        listener = null
        latest.clear()
        queue.values().forEach { discard(it, "Notification access was disconnected") }
        store.changed()
    }

    internal fun removed(service: RuleNotificationListener, key: String) {
        if (listener === service) latest[key]?.let { latest[key] = it.copy(active = false) }
    }

    internal fun posted(service: RuleNotificationListener, sbn: StatusBarNotification) {
        if (listener !== service || !AutomationAccess.notificationGranted(app)) return
        val notification = service.read(sbn) ?: return removed(service, sbn.key)
        val snapshot = remember(notification, service.reply(sbn))
        val now = SystemClock.elapsedRealtime()
        if (!guard.observe(notification, now)) return
        for (rule in store.rules()) {
            if (!rule.enabled || !RuleMatcher.matches(rule, notification) || AutomationAccess.ruleProblem(app, rule) != null) continue
            when (guard.consider(rule, notification, System.currentTimeMillis())) {
                RuleGuard.Decision.SUPPRESS -> Unit
                RuleGuard.Decision.CAP_REACHED -> Notifications.ruleLimit(app, rule.id, rule.name)
                RuleGuard.Decision.FIRE -> {
                    enqueue(rule, snapshot, now)
                    break
                }
            }
        }
    }

    private fun remember(notification: RuleNotification, reply: RuleNotificationListener.Reply?): Snapshot {
        val previous = latest.remove(notification.key)
        val unchanged = previous?.active == true && previous.notification == notification &&
            previous.reply?.identity == reply?.identity
        val snapshot = Snapshot(notification, if (unchanged) checkNotNull(previous).revision else ++nextRevision, reply)
        latest[notification.key] = snapshot
        if (latest.size > 120) latest.remove(latest.keys.first())
        return snapshot
    }

    internal fun test(rule: NotificationRule): String {
        AutomationAccess.ruleProblem(app, rule)?.let { return it }
        if (listener == null) return "Waiting for Android to connect notification access."
        val snapshot = latest.values.lastOrNull { RuleMatcher.matches(rule, it.notification) }
            ?: return "No recent matching notification. Post one and try again."
        return if (enqueue(rule, snapshot, SystemClock.elapsedRealtime(), test = true)) {
            "Test requested. Follow the run in Backstage."
        } else "Enable the automation approval notification channel."
    }

    private fun enqueue(rule: NotificationRule, snapshot: Snapshot, now: Long, test: Boolean = false): Boolean {
        val run = RuleRun(UUID.randomUUID().toString(), rule, snapshot.notification, now, snapshot.revision,
            state = if (test) RuleRun.State.READY else if (rule.approval == RuleApproval.ASK) RuleRun.State.ASKING else RuleRun.State.COUNTING,
            test = test)
        if (!test && !Notifications.ruleApproval(app, run)) return false
        queue.offer(run).forEach {
            Notifications.cancelAutomation(app, it.token)
            record(it, "Replaced by a newer match")
        }
        pump()
        return true
    }

    internal fun action(token: String, action: RuleAction) {
        val run = queue.values().firstOrNull { it.token == token } ?: return Notifications.cancelAutomation(app, token)
        val now = SystemClock.elapsedRealtime()
        val updated = queue.update(token, action, now)
        if (updated == null) discard(run, if (now >= run.expiresAt) "Expired" else "Skipped")
        if (updated != null && updated.state != run.state && !updated.test) Notifications.ruleApproval(app, updated)
        pump()
    }

    private fun pump() {
        main.removeCallbacks(tick)
        val now = SystemClock.elapsedRealtime()
        if (queue.values().isEmpty()) return holdCountdownWakeLock(null, now)
        val rules = store.rules().associateBy(NotificationRule::id)
        val locked = app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        for (run in queue.values()) {
            val eligible = rules[run.rule.id] == run.rule && (run.test || run.rule.enabled)
            when {
                now >= run.expiresAt -> discard(run, "Expired")
                !eligible -> discard(run, "Rule changed")
                listener == null || AutomationAccess.ruleProblem(app, run.rule) != null -> discard(run, "Notification access unavailable")
                !run.test && !Notifications.ruleApprovalAvailable(app) ->
                    discard(run, "Countdown notification unavailable")
                else -> {
                    val updated = queue.update(run.token, RuleAction.TICK, now) ?: continue
                    if (updated.state != run.state && !updated.test && !Notifications.ruleApproval(app, updated)) {
                        discard(updated, "Countdown notification unavailable")
                        continue
                    }
                    val controller = AgentAccess.controller()
                    if (updated.state != RuleRun.State.READY || running || controller == null || controller.state.value.busy) continue
                    val target = ScheduleRunPolicy.targetWhileLocked(run.rule.target, locked,
                        ScheduleRunPolicy.desktopAvailableWhileLocked(app), ScheduleRunPolicy.hiddenAvailableWhileLocked(),
                        com.eggman.backstage.data.Settings(app).defaultTarget) ?: continue
                    start(updated, target, controller)
                }
            }
        }
        val pending = queue.values()
        holdCountdownWakeLock(pending.filter { it.state == RuleRun.State.COUNTING }.maxOfOrNull { it.startsAt }, now)
        if (pending.isNotEmpty()) main.postDelayed(tick, 1_000)
    }

    private fun holdCountdownWakeLock(until: Long?, now: Long) {
        if (until == null && countdownWakeUntil == 0L) return
        runCatching {
            val lock = countdownWakeLock ?: return
            if (until == null) {
                if (lock.isHeld) lock.release()
                countdownWakeUntil = 0
            } else if (countdownWakeUntil != until || !lock.isHeld) {
                // The device can sleep during the countdown, so keep the CPU awake through its deadline.
                lock.acquire((until - now).coerceAtLeast(0) + 2_000)
                countdownWakeUntil = until
            }
        }
    }

    private fun discard(run: RuleRun, status: String) {
        queue.remove(run.token)
        Notifications.cancelAutomation(app, run.token)
        record(run, status)
    }

    private fun record(run: RuleRun, status: String, at: Long = System.currentTimeMillis()) {
        store.record(run.rule.id, event = false, AutomationStore.Run(at, status))
    }

    private fun start(run: RuleRun, target: Target, controller: AgentController) {
        queue.remove(run.token)
        Notifications.cancelAutomation(app, run.token)
        val started = System.currentTimeMillis()
        val request = run.notification.task(run.rule, target)
        originalReply = ActiveRun(run, request)
        running = true
        val handle = runCatching { controller.submit(request) }.getOrNull()
        if (handle == null) {
            originalReply = null
            running = false
            record(run, "Agent unavailable", started)
            return
        }
        record(run, "Running", started)
        SurfaceScope.launch(Dispatchers.Main.immediate) {
            try {
                record(run, handle.await().status.name, started)
            } finally {
                originalReply = null
                running = false
                pump()
            }
        }
    }

    internal suspend fun replyRecipient(request: TaskRequest): Result<String> = withContext(Dispatchers.Main.immediate) {
        resolveReply(request).map { (_, run, _) ->
            val n = run.notification
            val sender = OneTimeCodes.mask(UntrustedText.clean(n.sender)).take(200)
            val conversation = OneTimeCodes.mask(UntrustedText.clean(n.conversationTitle)).take(200)
            when {
                // A direct reply goes to the whole conversation, not only to the person who wrote last.
                conversation.isNotBlank() -> "everyone in ${org.json.JSONObject.quote(conversation)} (last message from " +
                    "${org.json.JSONObject.quote(sender)}) in ${n.packageName}"
                sender.isBlank() -> n.packageName
                else -> "${org.json.JSONObject.quote(sender)} in ${n.packageName}"
            }
        }
    }

    internal suspend fun sendReply(request: TaskRequest, text: String): String? = withContext(Dispatchers.Main.immediate) {
        resolveReply(request).fold(onSuccess = { (service, run, reply) ->
            runCatching { reply.send(service, text) }.fold(
                onSuccess = {
                    guard.didReply(run.notification, text, SystemClock.elapsedRealtime())
                    originalReply = null
                    null
                },
                onFailure = { "The app can no longer receive a reply to this notification." },
            )
        }, onFailure = { it.message ?: "The notification is unavailable." })
    }

    private fun resolveReply(request: TaskRequest) = runCatching {
        val run = originalReply?.takeIf { it.request === request }?.ruleRun
            ?: error("There is no original notification available to reply to.")
        val service = listener?.takeIf { AutomationAccess.notificationGranted(app) } ?: error("Notification access is unavailable.")
        val current = service.active(run.notification.key) ?: error("The original notification is gone.")
        val snapshot = latest[current.key] ?: error("The original notification has expired.")
        require(snapshot.active && snapshot.revision == run.replyRevision && service.read(current) == run.notification) {
            "The original notification has changed. Reply from the app instead."
        }
        val reply = service.reply(current) ?: error("This notification has no direct reply action.")
        require(snapshot.reply?.identity == reply.identity) { "The notification's reply action has changed." }
        Triple(service, run, reply)
    }

    companion object {
        @Volatile internal var current: AutomationRules? = null
            private set

        fun install(context: Context): AutomationRules {
            val app = context.applicationContext
            val runtime = current ?: synchronized(this) {
                current ?: AutomationRules(app).also { current = it }
            }
            DeviceEvents.install(app)
            return runtime
        }
    }
}
