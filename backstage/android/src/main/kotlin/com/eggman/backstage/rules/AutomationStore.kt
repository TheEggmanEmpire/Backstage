package com.eggman.backstage.rules

import android.content.Context
import com.eggman.backstage.agent.api.Target
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

object AutomationCodec {
    const val PREFS = "backstage_rule_settings"
    const val RULES = "rules"
    const val EVENTS = "events"

    fun encodeRules(rules: List<NotificationRule>): String = JSONArray().apply {
        rules.forEach { rule ->
            put(JSONObject().put("id", rule.id).put("name", rule.name).put("enabled", rule.enabled)
                .put("packages", JSONArray(rule.packages)).put("sender", rule.sender).put("words", JSONArray(rule.words))
                .put("wordMatch", rule.wordMatch.name).put("instruction", rule.instruction).put("target", rule.target.name)
                .put("approval", rule.approval.name).put("countdownSeconds", rule.countdownSeconds)
                .put("cooldownSeconds", rule.cooldownSeconds).put("maxPerHour", rule.maxPerHour)
                .put("createdBy", rule.createdBy.name))
        }
    }.toString()

    fun decodeRules(json: String?): List<NotificationRule> = decode(json) { obj ->
        NotificationRule(
            id = obj.getString("id"), name = obj.getString("name"), enabled = obj.optBoolean("enabled", true),
            packages = obj.strings("packages"), sender = obj.optString("sender"), words = obj.strings("words"),
            wordMatch = enumValueOf(obj.optString("wordMatch", "ANY")), instruction = obj.getString("instruction"),
            target = enumValueOf(obj.optString("target", "AUTO")), approval = enumValueOf(obj.optString("approval", "ASK")),
            countdownSeconds = obj.optInt("countdownSeconds", 10), cooldownSeconds = obj.optInt("cooldownSeconds", 60),
            maxPerHour = obj.optInt("maxPerHour", 10), createdBy = enumValueOf(obj.optString("createdBy", "UI")),
        ).validate()
    }.also { require(it.map(NotificationRule::id).distinct().size == it.size) { "Duplicate rule ID." } }

    fun encodeEvents(events: List<DeviceEventTrigger>): String = JSONArray().apply {
        events.forEach { event ->
            put(JSONObject().put("id", event.id).put("name", event.name).put("enabled", event.enabled)
                .put("kind", event.kind.name).put("instruction", event.instruction).put("target", event.target.name)
                .put("device", event.device).put("batteryPercent", event.batteryPercent).put("savedInUi", event.savedInUi))
        }
    }.toString()

    fun decodeEvents(json: String?): List<DeviceEventTrigger> = decode(json) { obj ->
        DeviceEventTrigger(
            id = obj.getString("id"), name = obj.getString("name"), kind = enumValueOf(obj.getString("kind")),
            instruction = obj.getString("instruction"), enabled = obj.optBoolean("enabled", true),
            target = enumValueOf<Target>(obj.optString("target", "AUTO")), device = obj.optString("device"),
            batteryPercent = obj.optInt("batteryPercent", 20), savedInUi = obj.optBoolean("savedInUi", false),
        ).validate()
    }.also { require(it.map(DeviceEventTrigger::id).distinct().size == it.size) { "Duplicate trigger ID." } }

    fun portable(
        key: String,
        json: String,
        ruleAccessible: (NotificationRule) -> Boolean = { true },
        eventAccessible: (DeviceEventTrigger) -> Boolean = { true },
        importing: Boolean = false,
    ): String = when (key) {
        RULES -> encodeRules(decodeRules(json).map { it.copy(enabled = it.enabled && ruleAccessible(it)) })
        EVENTS -> encodeEvents(decodeEvents(json).map {
            it.copy(enabled = it.enabled && eventAccessible(it), savedInUi = it.savedInUi && !importing)
        })
        else -> error("Unknown automation setting")
    }

    private fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { list ->
        List(list.length()) { list.getString(it) }
    }.orEmpty()

    private fun <T> decode(json: String?, item: (JSONObject) -> T): List<T> {
        if (json == null) return emptyList()
        val parser = JSONTokener(json)
        val list = parser.nextValue() as? JSONArray ?: error("Expected an automation list.")
        require(parser.nextClean() == '\u0000' && list.length() <= 200) { "Invalid automation list." }
        return List(list.length()) { item(list.getJSONObject(it)) }
    }
}

class AutomationStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences(AutomationCodec.PREFS, Context.MODE_PRIVATE)
    private val history = context.getSharedPreferences("backstage_rule_history", Context.MODE_PRIVATE)
    private val _changes = MutableStateFlow(0)
    val changes = _changes.asStateFlow()

    @Synchronized fun rules(): List<NotificationRule> =
        runCatching { AutomationCodec.decodeRules(prefs.getString(AutomationCodec.RULES, null)) }.getOrDefault(emptyList())

    @Synchronized fun events(): List<DeviceEventTrigger> =
        runCatching { AutomationCodec.decodeEvents(prefs.getString(AutomationCodec.EVENTS, null)) }.getOrDefault(emptyList())

    @Synchronized fun save(rule: NotificationRule) {
        rule.validate()
        val updated = rules().replace(rule, NotificationRule::id)
        require(updated.size <= 200) { "Up to 200 notification rules can be saved." }
        prefs.edit().putString(AutomationCodec.RULES, AutomationCodec.encodeRules(updated)).apply()
        changed()
    }

    @Synchronized fun save(event: DeviceEventTrigger) {
        event.validate()
        val updated = events().replace(event, DeviceEventTrigger::id)
        require(updated.size <= 200) { "Up to 200 device events can be saved." }
        prefs.edit().putString(AutomationCodec.EVENTS, AutomationCodec.encodeEvents(updated)).apply()
        changed()
    }

    @Synchronized fun deleteRule(id: String, expected: NotificationRule? = null): Boolean {
        val list = rules()
        if (list.none { it.id == id && (expected == null || it == expected) }) return false
        prefs.edit().putString(AutomationCodec.RULES, AutomationCodec.encodeRules(list.filterNot { it.id == id })).apply()
        history.edit().remove("rule/$id").remove("guard/$id").apply()
        changed()
        return true
    }

    @Synchronized fun deleteEvent(id: String) {
        prefs.edit().putString(AutomationCodec.EVENTS, AutomationCodec.encodeEvents(events().filterNot { it.id == id })).apply()
        history.edit().remove("event/$id").apply()
        changed()
    }

    data class Run(val at: Long, val status: String)
    fun lastRun(id: String, event: Boolean): Run? = history.getString(historyKey(id, event), null)?.let { record ->
        record.substringBefore('|').toLongOrNull()?.let { Run(it, record.substringAfter('|')) }
    }

    @Synchronized fun record(id: String, event: Boolean, run: Run) {
        if (if (event) events().none { it.id == id } else rules().none { it.id == id }) return
        if (lastRun(id, event)?.at?.let { it > run.at } == true) return
        history.edit().putString(historyKey(id, event), "${run.at}|${run.status}").apply()
        changed()
    }

    internal fun ruleFires(id: String): RuleGuard.RateState = runCatching {
        val record = JSONObject(history.getString("guard/$id", null) ?: return RuleGuard.RateState())
        val entries = record.getJSONArray("fires")
        val fires = List(entries.length().coerceAtMost(100)) { index ->
            entries.getJSONArray(index).let { RuleGuard.Fire(it.getString(0), it.getLong(1)) }
        }
        RuleGuard.RateState(fires, record.optBoolean("warned"))
    }.getOrDefault(RuleGuard.RateState())

    @Synchronized internal fun saveRuleFires(id: String, state: RuleGuard.RateState) {
        if (rules().none { it.id == id }) return
        val entries = JSONArray()
        state.fires.forEach { entries.put(JSONArray().put(it.conversation).put(it.wallTime)) }
        val record = JSONObject().put("fires", entries).put("warned", state.warned)
        history.edit().putString("guard/$id", record.toString()).apply()
    }

    @Synchronized fun changed() { _changes.value++ }

    private fun historyKey(id: String, event: Boolean) = (if (event) "event/" else "rule/") + id

    private fun <T> List<T>.replace(value: T, id: (T) -> String): List<T> =
        if (none { id(it) == id(value) }) this + value else map { if (id(it) == id(value)) value else it }

    companion object {
        @Volatile private var instance: AutomationStore? = null
        fun get(context: Context): AutomationStore = instance ?: synchronized(this) {
            instance ?: AutomationStore(context.applicationContext).also { instance = it }
        }
    }
}
