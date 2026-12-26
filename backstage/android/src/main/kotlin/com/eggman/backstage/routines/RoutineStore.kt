package com.eggman.backstage.routines

import android.content.Context
import com.eggman.backstage.exec.Box
import com.eggman.backstage.exec.LaunchWindow
import com.eggman.backstage.exec.PopupPosition
import com.eggman.backstage.exec.TargetKind
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

interface RoutineStore {
    val revision: StateFlow<Int>
    fun list(): List<Routine>
    suspend fun save(routine: Routine)
    suspend fun edit(id: String, name: String, blanks: List<RoutineBlank>)
    suspend fun delete(id: String): Boolean
}

internal class PreferenceRoutineStore(context: Context) : RoutineStore {
    private val prefs = context.getSharedPreferences(RoutineCodec.PREFS, Context.MODE_PRIVATE)
    private val lock = Any()
    private val changes = MutableStateFlow(0)
    override val revision: StateFlow<Int> = changes

    override fun list(): List<Routine> = synchronized(lock) { read() }

    override suspend fun save(routine: Routine) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val routines = read()
            require(routines.none { it.id == routine.id || it.name.equals(routine.name, true) }) { "A routine with that name already exists." }
            require(routines.size < MAX_ROUTINES) { "Only $MAX_ROUTINES routines can be stored." }
            write(routines + routine)
        }
    }

    override suspend fun edit(id: String, name: String, blanks: List<RoutineBlank>) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val routines = read()
            require(routines.none { it.id != id && it.name.equals(name, true) }) { "A routine with that name already exists." }
            val current = routines.firstOrNull { it.id == id } ?: throw IllegalArgumentException("This routine was deleted.")
            require(current.blanks.map { it.name } == blanks.map { it.name }) { "The routine's blank names must stay the same." }
            val updated = current.copy(name = name, blanks = blanks, steps = RoutineValues.editSelectors(current, blanks))
            write(routines.map { if (it.id == id) updated else it })
        }
    }

    override suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val routines = read()
            val updated = routines.filterNot { it.id == id }
            if (routines.size == updated.size) return@synchronized false
            write(updated)
            true
        }
    }

    private fun read() = RoutineCodec.decode(runCatching { prefs.getString(RoutineCodec.KEY, null) }.getOrNull().orEmpty())

    private fun write(routines: List<Routine>) {
        check(prefs.edit().putString(RoutineCodec.KEY, RoutineCodec.encode(routines)).commit()) { "Could not save routines." }
        changes.value++
    }
}

object RoutineCodec {
    const val PREFS = "backstage_routines"
    const val KEY = "routines"
    private const val MAX_JSON = 4_000_000

    /** Backup form: only entries that pass every check of [decode] leave or enter the app. */
    fun portable(raw: String): String = encode(decode(raw))

    fun encode(routines: List<Routine>): String {
        require(routines.size <= MAX_ROUTINES)
        return JSONObject().put("version", ROUTINE_VERSION).put("routines", JSONArray(routines.map { routine ->
            encodeRoutine(routine).also { decodeRoutine(it) }
        })).toString().also { require(it.length <= MAX_JSON) { "Routine storage is full." } }
    }

    fun decode(raw: String): List<Routine> {
        if (raw.length > MAX_JSON) return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (root.opt("version") != ROUTINE_VERSION) return emptyList()
        val entries = root.optJSONArray("routines") ?: return emptyList()
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        return buildList {
            for (i in 0 until entries.length()) {
                val routine = runCatching { decodeRoutine(entries.getJSONObject(i)) }.getOrNull() ?: continue
                val name = routine.name.lowercase(java.util.Locale.ROOT)
                if (routine.id in ids || name in names) continue
                ids += routine.id
                names += name
                add(routine)
                if (size == MAX_ROUTINES) break
            }
        }
    }

    private fun encodeRoutine(r: Routine) = JSONObject()
        .put("id", r.id).put("name", r.name).put("version", r.version).put("target", r.target.name)
        .put("createdBy", r.createdBy)
        .put("blanks", JSONArray(r.blanks.map { JSONObject().put("name", it.name).put("default", it.default).put("selectsItem", it.selectsItem) }))
        .put("steps", JSONArray(r.steps.map(::encodeStep)))

    private fun decodeRoutine(o: JSONObject): Routine {
        require(o.opt("version") == ROUTINE_VERSION)
        val id = o.string("id", 36)
        require(UUID.fromString(id).toString() == id)
        val name = o.string("name", 120)
        require(name == name.trim() && name.isNotBlank() && name.none(Char::isISOControl) && !RoutinePrivacy.sensitive(name)) { "Invalid routine name." }
        val blanks = o.getJSONArray("blanks").objects(MAX_BLANKS) {
            val blank = it.string("name", 40)
            val default = it.string("default", MAX_VALUE)
            require(blankName.matches(blank) && !RoutinePrivacy.privateBlank(blank)) { "Invalid routine blank." }
            require(!RoutinePrivacy.sensitive(default)) { "The value for {$blank} looks private. Leave it empty and enter it on the device." }
            RoutineBlank(blank, default, it.bool("selectsItem"))
        }
        require(blanks.map { it.name }.distinct().size == blanks.size)
        val steps = o.getJSONArray("steps").objects(MAX_ROUTINE_STEPS, ::decodeStep)
        require(steps.isNotEmpty())
        val r = Routine(id, name, TargetKind.valueOf(o.string("target", 12)), steps, blanks, o.string("createdBy", 64))
        // Validate placement/expansion with synthetic values when a blank has no default.
        RoutineValues.fill(r, blanks.associate { it.name to "example" })
        return r
    }

    private fun encodeStep(step: RoutineStep): JSONObject {
        val o = JSONObject().put("frontPackage", step.frontPackage).put("nextPackage", step.nextPackage)
        fun kind(value: String) = o.put("kind", value)
        fun element(value: RoutineElement) = o.put("element", encodeElement(value))
        when (val a = step.action) {
            is RoutineAction.OpenApp -> {
                kind("open_app").put("package", a.packageName).put("slot", a.slot)
                    .put("window", a.window.name).put("position", a.position.name)
                a.bounds?.let { o.put("bounds", JSONArray(listOf(it.left, it.top, it.right, it.bottom))) }
            }
            is RoutineAction.OpenUrl -> kind("open_url").put("url", a.url)
            is RoutineAction.Tap -> { kind("tap"); element(a.element) }
            is RoutineAction.LongPress -> { kind("long_press"); element(a.element) }
            is RoutineAction.Type -> { kind("type").put("text", a.text).put("submit", a.submit); element(a.element) }
            is RoutineAction.Key -> kind("key").put("key", a.key)
            is RoutineAction.ScrollUntil -> {
                kind("scroll_until").put("direction", a.direction).put("times", a.times)
                element(a.element)
                a.container?.let { o.put("container", encodeElement(it)) }
            }
            is RoutineAction.WaitFor -> { kind("wait_for").put("quietMs", a.quietMs); a.element?.let { element(it) } }
            is RoutineAction.UserPause -> kind("user_pause").put("instruction", a.instruction)
        }
        return o
    }

    private fun decodeStep(o: JSONObject): RoutineStep {
        fun element() = decodeElement(o.getJSONObject("element"))
        val action = when (o.string("kind", 20)) {
            "open_app" -> RoutineAction.OpenApp(o.pkg("package").also { require(it.isNotEmpty()) },
                o.optionalString("slot", 24)?.also { require(it in com.eggman.backstage.tools.DESKTOP_SLOTS) },
                o.optJSONArray("bounds")?.let {
                    require(it.length() == 4)
                    Box(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3)).also { b -> require(!b.isEmpty) }
                },
                LaunchWindow.valueOf(o.string("window", 16)), PopupPosition.valueOf(o.string("position", 20)))
            "open_url" -> RoutineAction.OpenUrl(o.string("url", MAX_VALUE).also {
                require(!RoutinePrivacy.privateUrl(it) && RoutineValues.validUri(blankToken.replace(it, "example")))
            })
            "tap" -> RoutineAction.Tap(element())
            "long_press" -> RoutineAction.LongPress(element())
            "type" -> RoutineAction.Type(element(), o.string("text", MAX_VALUE).also { require(!RoutinePrivacy.sensitive(it)) }, o.bool("submit"))
            "key" -> RoutineAction.Key(o.string("key", 64).also { require(it.isNotBlank() && !RoutinePrivacy.sensitive(it)) })
            "scroll_until" -> RoutineAction.ScrollUntil(element(),
                o.string("direction", 5).also { require(it in setOf("up", "down", "left", "right")) },
                o.number("times").toInt().also { require(it in 1..10) },
                o.optJSONObject("container")?.let(::decodeElement))
            "wait_for" -> RoutineAction.WaitFor(o.optJSONObject("element")?.let(::decodeElement),
                o.number("quietMs").toLong().also { require(it in 0..MAX_ROUTINE_WAIT_MS) })
            "user_pause" -> RoutineAction.UserPause(o.string("instruction", MAX_LABEL).also { require(it.isNotBlank() && !RoutinePrivacy.sensitive(it)) })
            else -> error("Unknown routine step.")
        }
        return RoutineStep(o.pkg("frontPackage"), action, o.pkg("nextPackage"))
    }

    private fun encodeElement(e: RoutineElement) = JSONObject().put("text", e.text).put("resourceId", e.resourceId)
        .put("className", e.className).put("description", e.description).put("windowPackage", e.windowPackage).put("state", e.state)

    private fun decodeElement(o: JSONObject) = RoutineElement(o.string("text", MAX_LABEL), o.string("resourceId", MAX_LABEL),
        o.string("className", MAX_LABEL), o.string("description", MAX_LABEL), o.pkg("windowPackage"),
        o.string("state", 10).also { require(it in setOf("", "checked", "unchecked")) }).also {
        require(it.identifiable && it.windowPackage.isNotBlank() &&
            listOf(it.text, it.description).all { field -> RoutinePrivacy.label(field) == field } &&
            listOf(it.resourceId, it.className).all { field -> RoutinePrivacy.identifier(field) == field })
    }

    private val packageName = Regex("[A-Za-z_][A-Za-z0-9_.]*")
    private fun JSONObject.pkg(key: String) = string(key, MAX_LABEL).also { require(it.isEmpty() || packageName.matches(it)) }
    private fun JSONObject.string(key: String, max: Int): String = (get(key) as String).also { require(it.length <= max) }
    private fun JSONObject.optionalString(key: String, max: Int): String? = if (isNull(key)) null else string(key, max)
    private fun JSONObject.number(key: String): Number = get(key) as Number
    private fun JSONObject.bool(key: String): Boolean = get(key) as Boolean
    private fun <T> JSONArray.objects(max: Int, decode: (JSONObject) -> T): List<T> {
        require(length() <= max)
        return List(length()) { decode(getJSONObject(it)) }
    }
}
