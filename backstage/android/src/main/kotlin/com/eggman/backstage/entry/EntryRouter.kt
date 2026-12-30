package com.eggman.backstage.entry

/**
 * Turns an incoming intent into a UI-only action. Nothing here ever starts a task: external
 * entry points (deep link, share, PROCESS_TEXT, ASSIST) only prefill the composer or arm the
 * microphone, and the user confirms by pressing Send.
 */
object EntryRouter {

    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
    const val ACTION_PROCESS_TEXT = "android.intent.action.PROCESS_TEXT"
    const val ACTION_ASSIST = "android.intent.action.ASSIST"
    const val ACTION_VOICE_COMMAND = "android.intent.action.VOICE_COMMAND"
    const val ACTION_MAIN = "android.intent.action.MAIN"

    /** Internal (non-exported meaning) extras used by our own tile/notification/bubble intents. */
    const val EXTRA_VOICE = "com.eggman.backstage.extra.VOICE"
    /** Per-process secret that marks launches from our own components (tile, widgets); other apps cannot know it. */
    const val EXTRA_TRUST = "com.eggman.backstage.extra.TRUST"
    val trustToken: String = java.util.UUID.randomUUID().toString()
    const val EXTRA_SCREEN = "com.eggman.backstage.extra.SCREEN"

    /** With [Screen.SETTINGS]: the settings group to open, and whether its list of MCP tools starts open. Own intents only. */
    const val EXTRA_SETTINGS_GROUP = "com.eggman.backstage.extra.SETTINGS_GROUP"
    const val EXTRA_REVEAL_TOOLS = "com.eggman.backstage.extra.REVEAL_TOOLS"

    const val MAX_PREFILL = 4000
    const val MAX_FILES = 20

    enum class Screen { CHAT, HISTORY, DESKTOP, SCHEDULES, SETTINGS, SETUP, LICENSES, SKILLS }

    sealed interface Action {
        data object None : Action
        data class Prefill(val text: String, val attachment: Pair<String, String>? = null) : Action
        /** Files another app shared (content addresses): copied into the current chat and shown in the composer, with [text]. */
        data class Files(val uris: List<String>, val text: Prefill? = null, val refused: Int = 0) : Action
        /** Arm the microphone and submit what is heard (our own tile only). */
        data object Voice : Action
        /** Arm the microphone but only fill the composer: the user presses Send (ASSIST, deep links, other apps). */
        data object VoiceDraft : Action
        data class Open(val screen: Screen) : Action
    }

    data class Incoming(
        val action: String?,
        val dataUri: String? = null,
        val type: String? = null,
        val sendText: String? = null,
        val sendSubject: String? = null,
        val streams: List<String> = emptyList(),
        /** The app's package: its own content providers are not a source of shared files. */
        val ownPackage: String = "com.eggman.backstage",
        val processText: String? = null,
        val voiceExtra: Boolean = false,
        val screenExtra: String? = null,
        /** True when the intent came from our own process (tile/notification/bubble). */
        val internal: Boolean = false,
    )

    fun route(i: Incoming): Action = when (i.action) {
        ACTION_ASSIST, ACTION_VOICE_COMMAND -> Action.VoiceDraft
        ACTION_SEND, ACTION_SEND_MULTIPLE -> {
            val text = listOfNotNull(i.sendSubject?.takeIf { it.isNotBlank() }, i.sendText?.takeIf { it.isNotBlank() })
                .joinToString("\n").trim()
            val prefill = if (text.isEmpty()) null else Action.Prefill(
                "Help me with this:\n" + text.take(MAX_PREFILL),
                "shared_text" to text.take(MAX_PREFILL),
            )
            val files = i.streams.distinct().filter { shareable(it, i.ownPackage) }
            if (i.streams.isEmpty()) prefill ?: Action.None
            else Action.Files(files.take(MAX_FILES), prefill, refused = i.streams.distinct().size - minOf(files.size, MAX_FILES))
        }
        ACTION_PROCESS_TEXT -> i.processText?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { Action.Prefill("“${it.take(MAX_PREFILL)}”\n", "selected_text" to it.take(MAX_PREFILL)) } ?: Action.None
        ACTION_VIEW -> routeDeepLink(i.dataUri)
        else -> when {
            i.internal && i.voiceExtra -> Action.Voice
            i.internal && i.screenExtra != null -> screenOf(i.screenExtra)?.let { Action.Open(it) } ?: Action.None
            else -> Action.None
        }
    }

    /**
     * backstage://agent                     → chat
     * backstage://agent/<screen>            → chat|history|desktop|schedules|settings|setup|licenses
     * backstage://agent?prompt=<text>       → prefill only (never auto-run)
     * backstage://agent/voice               → arm the microphone
   */
    fun routeDeepLink(uri: String?): Action {
        if (uri == null) return Action.Open(Screen.CHAT)
        val m = Regex("^backstage://agent(/[^?#]*)?(\\?[^#]*)?").find(uri) ?: return Action.None
        val path = m.groupValues[1].trim('/').lowercase()
        val query = m.groupValues[2].removePrefix("?")
        val prompt = query.split('&').firstNotNullOfOrNull { kv ->
            val k = kv.substringBefore('=')
            if (k == "prompt" || k == "q") decode(kv.substringAfter('=', "")) else null
        }?.trim()
        return when {
            path == "voice" -> Action.VoiceDraft
            !prompt.isNullOrEmpty() -> Action.Prefill(prompt.take(MAX_PREFILL))
            path.isEmpty() -> Action.Open(Screen.CHAT)
            else -> screenOf(path)?.let { Action.Open(it) } ?: Action.Open(Screen.CHAT)
        }
    }

    /**
     * Whether a shared address may be read: only another app's content provider. A file path or one of the app's own
     * providers would make it read its private files for the app that shared them.
     */
    fun shareable(uri: String, ownPackage: String): Boolean {
        val authority = Regex("^content://([^/?#]+)/", RegexOption.IGNORE_CASE).find(uri)?.groupValues?.get(1) ?: return false
        val name = decode(authority).substringAfterLast('@').lowercase()
        val own = ownPackage.lowercase()
        return name.isNotEmpty() && name != own && !name.startsWith("$own.")
    }

    /** Whether speech captured for [action] is submitted without a tap on Send (our own tile/widgets only). */
    fun autoSubmits(action: Action): Boolean = action == Action.Voice

    private fun screenOf(name: String): Screen? = Screen.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    private fun decode(s: String): String = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}
