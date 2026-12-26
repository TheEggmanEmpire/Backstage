package com.eggman.backstage.routines

import com.eggman.backstage.exec.LaunchWindow
import com.eggman.backstage.exec.PopupPosition
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.tools.Args
import com.eggman.backstage.tools.parseBounds
import org.json.JSONObject

data class RoutineTrace(val taskId: String, val target: TargetKind, val steps: List<RoutineStep>)

/** Receives successful device calls only. The working trace and latest successful trace stay in memory. */
class RoutineRecorder {
    private var currentId: String? = null
    private var currentTarget: TargetKind? = null
    private val current = mutableListOf<Recorded>()
    private var problem: String? = null

    @Volatile var lastSuccessful: RoutineTrace? = null
        private set

    @Synchronized
    fun begin(taskId: String) {
        currentId = taskId
        currentTarget = null
        current.clear()
        problem = null
    }

    @Synchronized
    fun finish(taskId: String, success: Boolean) {
        if (currentId != taskId) return
        if (success) trace(taskId)?.let { lastSuccessful = it }
        currentId = null
        currentTarget = null
        current.clear()
        problem = null
    }

    @Synchronized
    fun issue(taskId: String): String? = problem.takeIf { currentId == taskId }

    @Synchronized
    internal fun unavailable(taskId: String, reason: String) {
        if (taskId == currentId && problem == null) problem = reason
    }

    @Synchronized
    fun trace(taskId: String): RoutineTrace? {
        if (taskId != currentId || problem != null || current.isEmpty()) return null
        val recorded = withoutSpelledInput(current)
        val steps = mutableListOf<RoutineStep>()
        // A task that began inside an app replays from any screen: the approved list shows the added launch.
        val first = recorded.first().step
        if (first.frontPackage.isNotBlank() && recorded.size < MAX_ROUTINE_STEPS && when (val a = first.action) {
                is RoutineAction.OpenApp, is RoutineAction.OpenUrl, is RoutineAction.UserPause -> recorded.first().scroll != null
                is RoutineAction.Key -> com.eggman.backstage.exec.KeyNames.normalize(a.key) != "home"
                else -> true
            }) steps += RoutineStep("", RoutineAction.OpenApp(first.frontPackage), first.frontPackage)
        var index = 0
        while (index < recorded.size) {
            val entry = recorded[index]
            val scroll = entry.scroll
            if (scroll == null) {
                val wait = entry.step.action as? RoutineAction.WaitFor
                val following = recorded.getOrNull(index + 1)?.takeIf { it.scroll == null }?.step
                // Waiting is for what the next step needs. Nothing else from the awaited screen is stored.
                val awaited = following?.takeIf { it.frontPackage == entry.step.nextPackage }?.let(::elementOf)
                steps += if (wait != null && awaited != null) entry.step.copy(action = RoutineAction.WaitFor(awaited)) else entry.step
                index++
                continue
            }
            var count = scroll.times
            var next = index + 1
            while (next < recorded.size) {
                val adjacent = recorded[next]
                val another = adjacent.scroll ?: break
                if (adjacent.step.frontPackage != entry.step.frontPackage ||
                    another.direction != scroll.direction || another.container != scroll.container) break
                count += another.times
                next++
            }
            val following = recorded.getOrNull(next)?.step
            val destination = following?.let(::elementOf)
            steps += if (destination != null && following?.frontPackage == entry.step.frontPackage) {
                entry.step.copy(action = RoutineAction.ScrollUntil(destination, scroll.direction, count.coerceAtMost(10), scroll.container))
            } else entry.step
            index = next
        }
        return RoutineTrace(taskId, checkNotNull(currentTarget), steps)
    }

    private fun elementOf(step: RoutineStep): RoutineElement? = when (val a = step.action) {
        is RoutineAction.Tap -> a.element
        is RoutineAction.LongPress -> a.element
        is RoutineAction.Type -> a.element
        else -> null
    }

    /**
     * Keypad taps, single keys and one-character fields spell out a PIN, a code or a card number one step at a time.
     * From three of them in one app on, all of that app's become a manual step.
     */
    private fun withoutSpelledInput(entries: List<Recorded>): List<Recorded> {
        fun character(e: Recorded) = when (val a = e.step.action) {
            is RoutineAction.Tap -> RoutinePrivacy.keypadKey(a.element)
            is RoutineAction.LongPress -> RoutinePrivacy.keypadKey(a.element)
            is RoutineAction.Type -> a.text.trim().length == 1
            else -> false
        }
        val spelled = entries.filter(::character).groupingBy { it.step.frontPackage }.eachCount().filterValues { it >= 3 }.keys
        val result = mutableListOf<Recorded>()
        var open = false
        for (entry in entries) {
            val hide = entry.step.frontPackage in spelled && character(entry)
            if (hide && open) result[result.lastIndex] = result.last().let { it.copy(step = it.step.copy(nextPackage = entry.step.nextPackage)) }
            else result += if (hide) Recorded(entry.step.copy(action = pause("Enter the characters.")), null) else entry
            open = hide
        }
        return result
    }

    private fun pause(reason: String) = RoutineAction.UserPause("Do this step on the device. $reason")

    @Synchronized
    fun record(
        taskId: String,
        toolName: String,
        args: JSONObject,
        target: TargetKind,
        element: RoutineElement?,
        frontPackage: String,
        nextPackage: String = "",
        secretField: Boolean = false,
    ) {
        if (currentId != taskId || problem != null) return
        val name = toolName.removePrefix("backstage_")
        val input = Args(args)
        val privateField = secretField || name == "type_text" && element?.let {
            RoutinePrivacy.privateField(it.description, "", it.resourceId)
        } == true
        val clean = element?.let { safeSelector(it, omitText = privateField || name == "type_text") }
        val resolvedApp = nextPackage.takeIf { it.isNotBlank() }
        var scroll: Scroll? = null
        val action = when (name) {
            "launch_app", "desktop_launch_app" -> resolvedApp?.let {
                RoutineAction.OpenApp(it, input.optString("slot"), runCatching { parseBounds(input) }.getOrNull(),
                    LaunchWindow.parse(input.optString("window")) ?: LaunchWindow.DEFAULT,
                    PopupPosition.parse(input.optString("position")) ?: PopupPosition.CENTER)
            } ?: pause("Open the app used in the recording.")
            "open_url" -> (args.opt("url") as? String)?.trim()?.takeIf {
                it.length <= MAX_VALUE && !RoutinePrivacy.privateUrl(it) && RoutineValues.validUri(it)
            }?.let { RoutineAction.OpenUrl(it) } ?: pause("Open the link manually.")
            "tap" -> if (privateField) pause("Select the private field.") else clean?.let { RoutineAction.Tap(it) }
                ?: pause("Tap the control used in the recording.")
            "long_press" -> if (privateField) pause("Select the private field.") else clean?.let { RoutineAction.LongPress(it) }
                ?: pause("Long-press the control used in the recording.")
            "type_text" -> {
                val value = args.opt("text") as? String
                when {
                    privateField || input.bool("secret", false) || value == null || RoutinePrivacy.sensitive(value) ->
                        pause(if (input.bool("submit", false)) "Enter and submit the private value." else "Enter the private value.")
                    clean == null || value.length > MAX_VALUE ->
                        pause(if (input.bool("submit", false)) "Enter and submit the text." else "Enter the text.")
                    else -> RoutineAction.Type(clean, value, input.bool("submit", false))
                }
            }
            "press_key" -> input.optString("key")?.takeIf {
                val key = com.eggman.backstage.exec.KeyNames.normalize(it)
                // A single character is typed input, and a paste enters whatever the clipboard holds.
                !privateField && it.length <= 64 && !RoutinePrivacy.sensitive(it) && key !in setOf("paste", "ctrl+v", "ctrl+shift+v") &&
                    (key.substringAfterLast('+').length > 1 || key.split('+').any { part -> part in setOf("ctrl", "control", "alt", "meta", "win", "cmd") }) &&
                    key.lastOrNull()?.isDigit() != true
            }?.let { RoutineAction.Key(it) } ?: pause("Press the key used in the recording.")
            "scroll" -> {
                val direction = input.optString("direction")?.lowercase()
                if (direction in setOf("up", "down", "left", "right") && (!input.has("index") || clean != null) &&
                    (nextPackage.isBlank() || nextPackage == frontPackage)) {
                    scroll = Scroll(checkNotNull(direction), (input.optInt("times") ?: 1).coerceIn(1, 5), clean)
                }
                pause("Scroll the screen to the content used in the recording.")
            }
            "wait" -> RoutineAction.WaitFor(quietMs = ((input.optDouble("seconds") ?: 2.0) * 1000).toLong().coerceIn(0, MAX_ROUTINE_WAIT_MS))
            "await_screen_change" -> RoutineAction.WaitFor(quietMs = 1_000)
            "pending_user_action" -> pause("The recording left this part to you.")
            else -> pause("Complete the ${name.replace('_', ' ').take(60)} action.")
        }
        if (currentTarget != null && currentTarget != target) {
            problem = "A routine can only replay one screen. This task used more than one."
            return
        }
        if (current.size >= MAX_ROUTINE_STEPS) {
            problem = "A routine can hold at most $MAX_ROUTINE_STEPS recorded steps."
            return
        }
        currentTarget = target
        current += Recorded(RoutineStep(frontPackage.take(MAX_LABEL), action, nextPackage.take(MAX_LABEL)), scroll)
    }

    private data class Recorded(val step: RoutineStep, val scroll: Scroll?)
    private data class Scroll(val direction: String, val times: Int, val container: RoutineElement?)

    private fun safeSelector(element: RoutineElement, omitText: Boolean): RoutineElement? {
        val description = if (omitText && element.text.isNotEmpty() && element.text in element.description) "" else element.description
        val text = if (omitText) "" else element.text
        // Without its label a selector would fall back to an id that every row of a list shares.
        if (RoutinePrivacy.label(text) != text || RoutinePrivacy.label(description) != description) return null
        return RoutineElement(text, RoutinePrivacy.identifier(element.resourceId), RoutinePrivacy.identifier(element.className),
            description, element.windowPackage, element.state,
        ).takeIf { it.identifiable && it.windowPackage.isNotBlank() && it.windowPackage.length <= MAX_LABEL }
    }
}
