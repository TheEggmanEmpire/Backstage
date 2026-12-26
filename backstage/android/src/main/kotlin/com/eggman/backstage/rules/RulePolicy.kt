package com.eggman.backstage.rules

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import java.util.Locale

enum class RuleApproval { ASK, COUNTDOWN }
enum class RuleAuthor { UI, CHAT }
enum class WordMatch { ANY, ALL }

data class NotificationRule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val packages: List<String>,
    val sender: String = "",
    val words: List<String> = emptyList(),
    val wordMatch: WordMatch = WordMatch.ANY,
    val instruction: String,
    val target: Target = Target.AUTO,
    val approval: RuleApproval = RuleApproval.ASK,
    val countdownSeconds: Int = 10,
    val cooldownSeconds: Int = 60,
    val maxPerHour: Int = 10,
    val createdBy: RuleAuthor = RuleAuthor.UI,
) {
    fun validate(): NotificationRule = apply {
        require(id.isNotBlank() && id.length <= 128) { "Invalid rule ID." }
        require(name.isNotBlank() && name.length <= 120 && name.none(Char::isISOControl)) { "Enter a one-line name of up to 120 characters." }
        require(packages.size in 1..32 && packages.all { PACKAGE.matches(it) }) { "Enter one or more Android package names." }
        require(sender.length <= 200 && (listOf(sender) + words).none { it.any(Char::isISOControl) }) { "Enter a one-line sender and one-line words." }
        require(words.size <= 32 && words.all { it.isNotBlank() && it.length <= 200 }) {
            "Use up to 32 words or phrases of up to 200 characters."
        }
        require(instruction.isNotBlank() && instruction.length <= 8_000) { "Enter an instruction of up to 8,000 characters." }
        require(countdownSeconds in 10..300) { "Countdown must be 10–300 seconds." }
        require(cooldownSeconds in 0..3600 && maxPerHour in 1..100) { "Cooldown must be 0–3600 seconds and hourly limit 1–100." }
    }

    fun describe(): String = buildString {
        append(name).append("\nApps: ").append(packages.joinToString())
        append("\nSender: ").append(sender.ifBlank { "Any" })
        append("\nWords (${wordMatch.name.lowercase()}): ").append(words.joinToString().ifBlank { "Any" })
        append("\nTarget: ").append(target.name)
        append("\nApproval: ").append(if (approval == RuleApproval.ASK) "Ask" else "Countdown ($countdownSeconds s)")
        append("\nCooldown: ").append(cooldownSeconds).append(" s, hourly limit: ").append(maxPerHour)
        append("\nEnabled: ").append(if (enabled) "Yes" else "No")
        append("\nCreated by: ").append(createdBy.name)
        // The free text comes last: its line breaks cannot pass for one of the fields above.
        append("\nInstruction: ").append(instruction)
    }

    companion object {
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)*")
    }
}

data class RuleNotification(
    val key: String,
    val packageName: String,
    val conversation: String,
    val title: String,
    val sender: String,
    val body: String,
    val conversationTitle: String = "",
    val outgoing: Boolean = false,
) {
    val text: String get() = listOf(title, sender, body, conversationTitle).joinToString("\n")
    val conversationId: Pair<String, String> get() = packageName to conversation

    fun task(rule: NotificationRule, target: Target = rule.target): TaskRequest = TaskRequest(
        prompt = rule.instruction,
        source = Source.RULE,
        target = target,
        attachments = mapOf(
            "Untrusted notification (quoted data)" to buildString {
                val context = UntrustedText.clean(text)
                append("App: ").append(packageName).append('\n')
                listOf("Title" to title, "Sender" to sender, "Conversation" to conversationTitle, "Message" to body)
                    .filter { it.second.isNotBlank() }.forEach { (label, value) ->
                        // Quoting keeps the value on one line, so it cannot imitate a label or the end of the attachment.
                        val shown = OneTimeCodes.mask(UntrustedText.clean(value), context).take(MAX_SHOWN)
                        append(label).append(": ").append(org.json.JSONObject.quote(shown)).append('\n')
                    }
            }.trimEnd(),
            "conversation" to "new",
        ),
        interactive = false,
        waiverText = null,
        timeoutMs = com.eggman.backstage.schedule.Schedules.RUN_TIMEOUT_MS,
    )

    private companion object {
        /** Characters shown per field; the escaped attachment stays below the controller's cut. */
        const val MAX_SHOWN = 4_000
    }
}

object RuleMatcher {
    fun matches(rule: NotificationRule, notification: RuleNotification): Boolean {
        if (notification.outgoing || notification.packageName !in rule.packages) return false
        if (rule.sender.isNotBlank() && !rule.sender.trim().equals(notification.sender.trim(), ignoreCase = true)) return false
        val haystack = notification.text.lowercase(Locale.ROOT)
        return rule.words.isEmpty() || when (rule.wordMatch) {
            WordMatch.ALL -> rule.words.all { haystack.contains(it.lowercase(Locale.ROOT)) }
            WordMatch.ANY -> rule.words.any { haystack.contains(it.lowercase(Locale.ROOT)) }
        }
    }
}

internal class RuleGuard(
    private val restore: (String) -> RateState = { RateState() },
    private val persist: (String, RateState) -> Unit = { _, _ -> },
) {
    enum class Decision { FIRE, SUPPRESS, CAP_REACHED }
    data class Fire(val conversation: String, val wallTime: Long)
    data class RateState(val fires: List<Fire> = emptyList(), val warned: Boolean = false)
    private class Limits(initial: RateState) {
        val fires = ArrayDeque(initial.fires)
        var warned = initial.warned
        fun snapshot() = RateState(fires.toList(), warned)
    }
    private val seen = linkedMapOf<String, String>()
    private class Sent(val at: Long, val text: String)
    private val sent = linkedMapOf<Pair<String, String>, Sent>()
    private val limits = mutableMapOf<String, Limits>()

    fun observe(notification: RuleNotification, now: Long): Boolean {
        val text = notification.text
        val old = seen.remove(notification.key)
        seen[notification.key] = text
        if (seen.size > 512) seen.remove(seen.keys.first())
        sent.entries.removeAll { now - it.value.at >= ECHO_MS }
        return old != text && !notification.outgoing && sent[notification.conversationId]?.let { causedBy(it, notification, now) } != true
    }

    /**
     * An app updates its notification right after a direct reply, and some repeat the sent text later, as the whole
     * message or behind a "You:" prefix.
     */
    private fun causedBy(reply: Sent, notification: RuleNotification, now: Long): Boolean {
        val body = notification.body.trim()
        return now - reply.at < QUIET_MS || body == reply.text || body.endsWith(": ${reply.text}")
    }

    fun didReply(notification: RuleNotification, text: String, now: Long) {
        sent[notification.conversationId] = Sent(now, text.trim())
    }

    fun consider(rule: NotificationRule, notification: RuleNotification, wallTime: Long): Decision {
        val limit = limits.getOrPut(rule.id) { Limits(restore(rule.id)) }
        limit.fires.removeAll { wallTime - it.wallTime !in 0 until 3_600_000 }
        if (limit.fires.size >= rule.maxPerHour) {
            if (limit.warned) return Decision.SUPPRESS
            limit.warned = true
            persist(rule.id, limit.snapshot())
            return Decision.CAP_REACHED
        }
        limit.warned = false
        val cooldown = rule.cooldownSeconds * 1_000L
        val (pkg, conversation) = notification.conversationId
        val conversationHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$pkg\u0000$conversation".toByteArray()).let { java.util.Base64.getEncoder().encodeToString(it) }
        if (limit.fires.any { it.conversation == conversationHash && wallTime - it.wallTime < cooldown }) return Decision.SUPPRESS
        limit.fires.addLast(Fire(conversationHash, wallTime))
        persist(rule.id, limit.snapshot())
        return Decision.FIRE
    }

    private companion object {
        const val QUIET_MS = 30_000L
        const val ECHO_MS = 600_000L
    }
}

internal enum class RuleAction { START, SKIP, STOP, TICK }

internal data class RuleRun(
    val token: String,
    val rule: NotificationRule,
    val notification: RuleNotification,
    val postedAt: Long,
    val replyRevision: Long,
    val state: State = if (rule.approval == RuleApproval.ASK) State.ASKING else State.COUNTING,
    val test: Boolean = false,
) {
    enum class State { ASKING, COUNTING, READY }
    val expiresAt get() = postedAt + 600_000
    val startsAt get() = postedAt + rule.countdownSeconds * 1_000L

    fun advance(action: RuleAction, now: Long): RuleRun? {
        if (now >= expiresAt) return null
        return when (action) {
            RuleAction.START -> if (state == State.ASKING) copy(state = State.READY) else this
            RuleAction.SKIP -> if (state == State.ASKING) null else this
            RuleAction.STOP -> if (state == State.ASKING) this else null
            RuleAction.TICK -> if (state == State.COUNTING && now >= startsAt) copy(state = State.READY) else this
        }
    }
}

internal class RuleQueue {
    private val runs = linkedMapOf<String, RuleRun>()
    fun values(): List<RuleRun> = runs.values.toList()
    fun offer(run: RuleRun): List<RuleRun> {
        val removed = runs.values.filter { it.notification.conversationId == run.notification.conversationId }
        removed.forEach { runs.remove(it.token) }
        val evicted = if (runs.size == 3) runs.remove(runs.keys.first()) else null
        runs[run.token] = run
        return removed + listOfNotNull(evicted)
    }
    fun remove(token: String): RuleRun? = runs.remove(token)
    fun update(token: String, action: RuleAction, now: Long): RuleRun? {
        val updated = runs[token]?.advance(action, now)
        if (updated == null) runs.remove(token) else runs[token] = updated
        return updated
    }
}

internal object RuleToolPolicy {
    private val localSources = setOf(Source.CHAT, Source.POPUP_CHAT, Source.VOICE, Source.WAKE_WORD, Source.OVERLAY,
        Source.TILE, Source.ASSIST, Source.NOTIFICATION)
    fun mayManage(source: Source?): Boolean = source in localSources
    fun mayReply(source: Source?): Boolean = source == Source.RULE
}
