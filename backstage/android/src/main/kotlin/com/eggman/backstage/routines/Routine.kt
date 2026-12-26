package com.eggman.backstage.routines

import com.eggman.backstage.exec.Box
import com.eggman.backstage.exec.LaunchWindow
import com.eggman.backstage.exec.PopupPosition
import com.eggman.backstage.exec.ScreenState
import com.eggman.backstage.exec.TargetKind
import com.eggman.backstage.exec.UiElement
import com.eggman.backstage.exec.UiNode
import java.net.URI
import java.net.URLEncoder

const val ROUTINE_VERSION = 1
const val MAX_ROUTINES = 50
const val MAX_ROUTINE_STEPS = 60
internal const val MAX_VALUE = 4_096
internal const val MAX_LABEL = 256
internal const val MAX_ROUTINE_WAIT_MS = 15_000L
internal const val MAX_BLANKS = 20
internal val blankName = Regex("[A-Za-z][A-Za-z0-9_]{0,39}")
internal val blankToken = Regex("\\{([A-Za-z][A-Za-z0-9_]{0,39})}")

data class Routine(
    val id: String,
    val name: String,
    val target: TargetKind,
    val steps: List<RoutineStep>,
    val blanks: List<RoutineBlank> = emptyList(),
    val createdBy: String,
    val version: Int = ROUTINE_VERSION,
)

data class RoutineBlank(val name: String, val default: String = "", val selectsItem: Boolean = false)

/**
 * Stable identity for an element on the recorded app's screen. The content of an editable field is never part of it.
 * [state] is "checked" or "unchecked" for a control that toggles, so a replay cannot flip it the wrong way.
 */
data class RoutineElement(
    val text: String,
    val resourceId: String,
    val className: String,
    val description: String,
    val windowPackage: String,
    val state: String = "",
) {
    val identifiable get() = text.isNotBlank() || resourceId.isNotBlank() || description.isNotBlank()
    /** Everything readable in the selector, so the approved step list shows each label that is stored. */
    val title get() = listOf(description, text).filter { it.isNotBlank() }.distinct().joinToString(" / ")
        .ifBlank { resourceId.substringAfterLast('/').ifBlank { className } }

    companion object {
        internal fun from(screen: ScreenState, element: UiElement): RoutineElement {
            val pkg = screen.windows.firstOrNull { it.id == element.windowId }?.packageName.orEmpty()
            val description = when {
                !element.editable -> element.description
                element.text.isNotBlank() && element.text in element.description -> ""
                else -> element.description.ifBlank { element.hint }
            }
            return RoutineElement(identity(element), element.resourceId, element.className, description,
                pkg.ifBlank { element.packageName }, element.traits.firstOrNull { it == "checked" || it == "unchecked" }.orEmpty())
        }

        /**
         * A row without its own text is named by its first word-like part ("Alice" of "3 · Alice · See you at 9"): the
         * rest is changing content that neither identifies the row nor belongs in storage. Without such a part the
         * row is [UNIDENTIFIED], which no selector may store or match.
         */
        private fun identity(element: UiElement): String = when {
            element.editable -> ""
            element.text.isNotBlank() -> element.text
            element.description.isNotBlank() || element.scrollable || element.label.isBlank() -> ""
            else -> element.label.split(" · ").map(String::trim).firstOrNull { part ->
                part.count(Char::isLetter).let { it >= 2 && it > part.count(Char::isDigit) } && part.lowercase() !in ROW_STATES
            } ?: UNIDENTIFIED
        }

        /** What a list row says about its state or day, which another row can say at the next replay. */
        private val ROW_STATES = ("unread|new|online|offline|active now|pinned|muted|draft|typing…|typing...|favorite|favourite|archived|sent|" +
            "delivered|read|seen|missed|verified|selected|today|yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|" +
            "wed|thu|fri|sat|sun|now|just now|am|pm|" +
            "ungelesen|neu|aktiv|angeheftet|fixiert|stumm|stummgeschaltet|entwurf|schreibt…|favorit|archiviert|gesendet|zugestellt|gelesen|" +
            "verpasst|heute|gestern|montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|jetzt|gerade eben|" +
            "未読|新着|オンライン|ピン留め|下書き|既読|今日|昨日|읽지 않음|온라인|고정됨|임시 저장|오늘|어제|未读|在线|置顶|草稿|今天|昨天|" +
            "não lida|não lido|fixado|fixada|rascunho|hoje|ontem|непрочитанное|в сети|закреплено|черновик|сегодня|вчера").split("|").toSet()

        private const val UNIDENTIFIED = UiNode.PASSWORD_MASK
    }
}

sealed interface RoutineAction {
    data class OpenApp(
        val packageName: String,
        val slot: String? = null,
        val bounds: Box? = null,
        val window: LaunchWindow = LaunchWindow.DEFAULT,
        val position: PopupPosition = PopupPosition.CENTER,
    ) : RoutineAction
    data class OpenUrl(val url: String) : RoutineAction
    data class Tap(val element: RoutineElement) : RoutineAction
    data class LongPress(val element: RoutineElement) : RoutineAction
    data class Type(val element: RoutineElement, val text: String, val submit: Boolean = false) : RoutineAction
    data class Key(val key: String) : RoutineAction
    data class ScrollUntil(val element: RoutineElement, val direction: String, val times: Int, val container: RoutineElement? = null) : RoutineAction
    data class WaitFor(val element: RoutineElement? = null, val quietMs: Long = 0) : RoutineAction
    data class UserPause(val instruction: String) : RoutineAction
}

data class RoutineStep(val frontPackage: String, val action: RoutineAction, val nextPackage: String = "") {
    fun description(revealValues: Boolean = false): String = when (val a = action) {
        is RoutineAction.OpenApp -> "Open ${a.packageName}"
        is RoutineAction.OpenUrl -> if (revealValues) "Open ${a.url}" else "Open link in ${nextPackage.ifBlank { "its app" }}"
        is RoutineAction.Tap -> "Tap ${a.element.title}"
        is RoutineAction.LongPress -> "Long-press ${a.element.title}"
        is RoutineAction.Type -> "Type in ${a.element.title}" +
            (if (revealValues) " (“${a.text}”)" else "") + (if (a.submit) " and press Enter" else "")
        is RoutineAction.Key -> "Press ${a.key}"
        is RoutineAction.ScrollUntil -> "Scroll ${a.direction} to ${a.element.title}"
        is RoutineAction.WaitFor -> a.element?.let { "Wait for ${it.title}" } ?: "Wait for the screen to settle"
        is RoutineAction.UserPause -> a.instruction
    }
}

internal object RoutinePrivacy {
    // Treat short digit groups and card-length runs as sensitive even in an unlabeled field.
    private val code = Regex("(?<!\\p{Nd})\\p{Nd}{4,8}(?!\\p{Nd})")
    private val grouped = Regex("(?<!\\p{Nd})\\p{Nd}(?:[ \\p{Zs}-]*\\p{Nd}){3,18}(?!\\p{Nd})")
    private val otpContext = Regex("otp|verification|one[ -]?time|security code|(?:^|[^a-z])pin(?:[^a-z]|$)", RegexOption.IGNORE_CASE)
    private val privateField = Regex("(?<![a-z0-9])(?:password|passcode|secret|cvv|cvc|card number|api key|access token)(?![a-z0-9])",
        RegexOption.IGNORE_CASE)
    private val card = Regex("(?<!\\p{Nd})\\p{Nd}{13,19}(?!\\p{Nd})")
    private val secretParameter = Regex("(?:^|[?&#;])[a-z0-9_.-]*(?:password|passwd|passcode|pwd|secret|token|otp|api_?key|signature|credential|session|cvv|cvc|card_?number|jwt)[a-z0-9_.-]*=" +
        "|(?:^|[?&#;])(?:pin|code|key|sig|auth|sid|ticket|nonce|state)=", RegexOption.IGNORE_CASE)
    /** "password is hunter2", "PIN: ab12", "Kennwort=…". */
    private val spokenSecret = Regex("(?<![\\p{L}\\p{N}])(?:password|passwort|kennwort|passcode|passphrase|pin|otp|secret|api key|access token|contraseña|mot de passe)" +
        "(?:\\s+(?:is|ist|es|est))?\\s*[:=]\\s*\\S|(?<![\\p{L}\\p{N}])(?:password|passwort|kennwort|passcode|passphrase|contraseña|mot de passe)\\s+(?:is|ist|es|est)\\s+\\S",
        RegexOption.IGNORE_CASE)
    /** A long unbroken run of letters and digits reads as a key or a capability link, not as a word. */
    private val opaque = Regex("(?=[A-Za-z_]*\\d)(?=[\\d_]*[A-Za-z])[A-Za-z0-9_]{20,}")
    private val isoDate = Regex("(?<!\\p{Nd})(?:19|20)\\d\\d-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?!\\p{Nd})")
    private val keypadLabel = Regex("\\p{Nd}(?:[\\s,]+\\p{Lu}{1,5})?|[\\p{L}*#]")
    private val keypadId = Regex("(?:^|.*[_-])(?:key|digit|num|number|pin|btn|button)[_-]?\\d", RegexOption.IGNORE_CASE)

    /** One key of an on-screen keypad or keyboard. Several of them in a row spell out what the user entered. */
    fun keypadKey(element: RoutineElement): Boolean =
        listOf(element.text, element.description).any { keypadLabel.matches(it.trim()) } || keypadId.matches(element.resourceId)

    fun sensitive(input: String): Boolean {
        val value = isoDate.replace(input, "date")
        if (spokenSecret.containsMatchIn(value) || opaque.containsMatchIn(value)) return true
        val group = grouped.findAll(value.trim()).any {
            val digits = it.value.count(Char::isDigit)
            digits >= 13 || digits in 4..8 && (it.value.trim() == value.trim() || otpContext.containsMatchIn(value))
        }
        return group || code.containsMatchIn(value) || card.containsMatchIn(value)
    }

    fun privateField(label: String, hint: String, resourceId: String): Boolean {
        if (com.eggman.backstage.a11y.TextInputPolicy.isSecretField(editable = true, label = label, hint = hint, resourceId = resourceId)) return true
        val names = "$label $hint ${resourceId.substringAfterLast('/')}".replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .replace('_', ' ').replace('-', ' ')
        return privateField.containsMatchIn(names)
    }

    fun privateUrl(value: String): Boolean {
        val decoded = runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        return sensitive(decoded) || secretParameter.containsMatchIn(decoded) ||
            Regex("^[a-z][a-z0-9+.-]*://[^/?#]*@", RegexOption.IGNORE_CASE).containsMatchIn(decoded)
    }

    fun label(value: String): String = value.takeIf { it.length <= MAX_LABEL && !sensitive(it) && UiNode.PASSWORD_MASK !in it }.orEmpty()

    /** Resource ids and class names are the app developer's constants; only runs of digits could carry user data. */
    fun identifier(value: String): String = value.takeIf { it.length <= MAX_LABEL && !code.containsMatchIn(it) && !card.containsMatchIn(it) && UiNode.PASSWORD_MASK !in it }.orEmpty()

    /** A blank called "pin" or "password" asks for a value that must be entered on the device. */
    fun privateBlank(name: String): Boolean = privateField(name, "", name)
}

/** Expands only the approved template fields. Substituted input is never interpreted as a second template. */
object RoutineValues {
    fun fill(routine: Routine, values: Map<String, String>): List<RoutineStep> {
        val blanks = routine.blanks.associateBy { it.name }
        require(values.keys.all { it in blanks }) { "Unknown routine blank." }
        val resolved = blanks.mapValues { (name, blank) ->
            (values[name] ?: blank.default).also {
                require(it.isNotBlank()) { "Enter a value for {$name}." }
                require(it.length <= MAX_VALUE && !RoutinePrivacy.sensitive(it)) { "Enter {$name} manually on the device." }
            }
        }
        fun expand(input: String, url: Boolean = false): String = blankToken.replace(input) { token ->
            val value = resolved[token.groupValues[1]] ?: return@replace token.value
            if (url) encode(value) else value
        }.also { require(it.length <= MAX_VALUE) { "Expanded routine value is too long." } }
        fun item(input: String): String = blankToken.replace(input) { token ->
            val blank = blanks[token.groupValues[1]] ?: return@replace token.value
            require(blank.selectsItem) { "Only a blank marked Selects an item can change an element." }
            resolved.getValue(blank.name)
        }.also { require(it.length <= MAX_LABEL) { "Expanded element label is too long." } }
        fun selector(element: RoutineElement) = element.copy(text = item(element.text), description = item(element.description))
        return routine.steps.map { step ->
            val action = when (val a = step.action) {
                is RoutineAction.OpenUrl -> a.copy(url = expandUrl(a.url, blanks.keys) { expand(it, url = true) })
                is RoutineAction.Tap -> a.copy(element = selector(a.element))
                is RoutineAction.LongPress -> a.copy(element = selector(a.element))
                is RoutineAction.Type -> a.copy(element = selector(a.element), text = expand(a.text))
                is RoutineAction.ScrollUntil -> a.copy(element = selector(a.element), container = a.container?.let(::selector))
                is RoutineAction.WaitFor -> a.copy(element = a.element?.let(::selector))
                else -> a
            }
            step.copy(action = action)
        }
    }

    /** Converts captured example values into named blanks. Selector substitutions are opt-in. */
    internal fun template(steps: List<RoutineStep>, blanks: List<RoutineBlank>): List<RoutineStep> {
        require(blanks.size <= MAX_BLANKS && blanks.map { it.name }.distinct().size == blanks.size &&
            blanks.all { blankName.matches(it.name) && it.default.length <= MAX_VALUE && !RoutinePrivacy.sensitive(it.default) }) {
            "Invalid routine blanks."
        }
        require(blanks.none { RoutinePrivacy.privateBlank(it.name) }) { "A blank cannot hold a password, code, or card detail." }
        val used = mutableSetOf<String>()
        fun replace(input: String, candidates: List<RoutineBlank>, url: Boolean = false): String {
            val byName = candidates.associateBy { it.name }
            blankToken.findAll(input).forEach { token -> byName[token.groupValues[1]]?.let { used += it.name } }
            val examples = candidates.filter { it.default.isNotBlank() }.sortedByDescending { it.default.length }
            val pairs = examples.flatMap { blank ->
                val literal = if (url) listOf(encode(blank.default), URLEncoder.encode(blank.default, "UTF-8"), blank.default) else listOf(blank.default)
                literal.distinct().map { it to blank }
            }.toMap()
            val existing = blankToken.pattern
            val alternatives = pairs.keys.joinToString("|") { wholeWord(it) }
            val pattern = Regex(if (alternatives.isEmpty()) existing else "$existing|$alternatives")
            return pattern.replace(input) tokens@ { match ->
                val blank = pairs[match.value]?.takeUnless { blankToken.matches(match.value) } ?: return@tokens match.value
                used += blank.name
                "{${blank.name}}"
            }
        }
        fun item(e: RoutineElement): RoutineElement {
            val selectors = blanks.filter { it.selectsItem }
            return e.copy(text = replace(e.text, selectors), description = replace(e.description, selectors))
        }
        val templated = steps.map { step ->
            step.copy(action = when (val a = step.action) {
                is RoutineAction.Type -> a.copy(text = replace(a.text, blanks), element = item(a.element))
                is RoutineAction.OpenUrl -> a.copy(url = expandUrl(a.url, blanks.map { it.name }.toSet()) { replace(it, blanks, url = true) })
                is RoutineAction.Tap -> a.copy(element = item(a.element))
                is RoutineAction.LongPress -> a.copy(element = item(a.element))
                is RoutineAction.ScrollUntil -> a.copy(element = item(a.element), container = a.container?.let(::item))
                is RoutineAction.WaitFor -> a.copy(element = a.element?.let(::item))
                else -> a
            })
        }
        require(blanks.all { it.name in used }) { "Each blank needs a matching example value or placeholder in a step." }
        return templated
    }

    /** [literal] not cut out of a longer Latin word or number: "Al" never matches inside "Alice". A %20 ends a word too. */
    private fun wholeWord(literal: String): String {
        fun Char.joins() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
        return (if (literal.first().joins()) "(?:(?<![A-Za-z0-9])|(?<=%[0-9A-Fa-f]{2}))" else "") + Regex.escape(literal) +
            if (literal.last().joins()) "(?![A-Za-z0-9])" else ""
    }

    internal fun editSelectors(routine: Routine, blanks: List<RoutineBlank>): List<RoutineStep> {
        val changes = routine.blanks.zip(blanks).filter { (old, edited) -> old.selectsItem != edited.selectsItem }
        if (changes.isEmpty()) return routine.steps
        val enabled = changes.filter { (_, edited) -> edited.selectsItem }.map { it.second.name }.toSet()
        val used = mutableSetOf<String>()
        fun field(label: String): String = changes.fold(label) { input, (old, edited) ->
            val token = "{${old.name}}"
            val original = old.default.ifBlank { edited.default }
            if (edited.selectsItem) {
                if (original.isBlank()) return@fold input
                val literal = Regex.escape(original)
                val pattern = Regex("(?<![\\p{L}\\p{N}_])$literal(?![\\p{L}\\p{N}_])")
                pattern.replace(input) { used += old.name; token }
            } else if (token in input) {
                require(original.isNotBlank()) { "Enter a fixed value before turning off Selects an item for $token." }
                input.replace(token, original)
            } else input
        }
        fun item(e: RoutineElement) = e.copy(text = field(e.text), description = field(e.description))
        val steps = routine.steps.map { step ->
            step.copy(action = when (val a = step.action) {
                is RoutineAction.Tap -> a.copy(element = item(a.element))
                is RoutineAction.LongPress -> a.copy(element = item(a.element))
                is RoutineAction.Type -> a.copy(element = item(a.element))
                is RoutineAction.ScrollUntil -> a.copy(element = item(a.element), container = a.container?.let(::item))
                is RoutineAction.WaitFor -> a.copy(element = a.element?.let(::item))
                else -> a
            })
        }
        require(used.containsAll(enabled)) { "The blank's example must match a label in a recorded step." }
        return steps
    }

    private fun expandUrl(url: String, names: Set<String>, expandParameter: (String) -> String): String {
        val fragmentAt = url.indexOf('#').let { if (it < 0) url.length else it }
        val queryAt = url.indexOf('?').takeIf { it in 0 until fragmentAt }
        fun fixed(part: String): String {
            require(blankToken.findAll(part).none { it.groupValues[1] in names }) { "URL blanks belong in query values." }
            return part
        }
        if (queryAt == null) return fixed(url)
        val query = url.substring(queryAt + 1, fragmentAt).split('&').joinToString("&") { pair ->
            val equals = pair.indexOf('=')
            if (equals < 0) fixed(pair) else fixed(pair.substring(0, equals + 1)) + expandParameter(pair.substring(equals + 1))
        }
        return fixed(url.substring(0, queryAt + 1)) + query + fixed(url.substring(fragmentAt))
    }

    internal fun validUri(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return scheme !in com.eggman.backstage.exec.SafeIntents.blockedSchemes &&
            (scheme !in setOf("http", "https") || !uri.host.isNullOrBlank())
    }

    private fun encode(input: String) = URLEncoder.encode(input, "UTF-8").replace("+", "%20").replace("*", "%2A")
}
