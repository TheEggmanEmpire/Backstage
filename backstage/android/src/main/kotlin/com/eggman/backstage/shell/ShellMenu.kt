package com.eggman.backstage.shell

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the app's one menu shares between its Flutter pages and the agent's pages: Dextop's settings categories, whose
 * localized titles the Flutter side knows, and the keys under which both sides keep the menu's state. The keys lie in
 * Flutter's own preference file, which Dart reads without the "flutter." prefix.
 */
object ShellMenu {
    data class Entry(val id: String, val title: String)

    const val PREFERENCES = "FlutterSharedPreferences"
    /** Boolean: the pane stays open beside the page in a wide window. Open unless the user closed it. */
    const val KEY_PANE_OPEN = "flutter.backstage_menu_open"
    /** Booleans: whether each block of settings is unfolded. */
    const val KEY_BACKSTAGE_OPEN = "flutter.backstage_menu_backstage"
    const val KEY_DEXTOP_OPEN = "flutter.backstage_menu_dextop"
    /** From this window width (dp) on the menu is a pane beside the page; below it, it lies over the page. */
    const val PANE_MIN_WIDTH = 720
    const val PANE_WIDTH = 280

    /** The pane is open until the user closes it; a block is folded until a page inside it opens or the user unfolds it. */
    fun isOpen(context: Context, key: String): Boolean =
        runCatching { state(context).getBoolean(key, key == KEY_PANE_OPEN) }.getOrDefault(key == KEY_PANE_OPEN)

    fun setOpen(context: Context, key: String, open: Boolean) {
        if (isOpen(context, key) != open) state(context).edit().putBoolean(key, open).apply()
    }

    fun state(context: Context): SharedPreferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    private const val KEY_DEXTOP_ENTRIES = "dextop_entries"
    private const val STORE = "backstage_menu"
    /** Shown until the Flutter side has sent its own list once. Their ids are the sections of its settings page. */
    private val DEFAULT = listOf(Entry("display", "Display"), Entry("mouse", "Mouse"), Entry("keyboard", "Keyboard"), Entry("apps", "Apps"),
        Entry("interaction", "Input and gestures"), Entry("status", "Status and diagnosis"), Entry("device", "Device and permissions"), Entry("about", "App information"))
    private val entries = MutableStateFlow(DEFAULT)
    val dextop: StateFlow<List<Entry>> = entries

    fun load(context: Context) {
        val stored = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(KEY_DEXTOP_ENTRIES, null) ?: return
        parse(stored)?.let { entries.value = it }
    }

    fun setDextop(context: Context, list: List<Entry>) {
        if (list.isEmpty() || list == entries.value) return
        entries.value = list
        val json = JSONArray(list.map { JSONObject().put("id", it.id).put("title", it.title) }).toString()
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putString(KEY_DEXTOP_ENTRIES, json).apply()
    }

    internal fun parse(json: String): List<Entry>? = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it) }.map { Entry(it.getString("id"), it.getString("title")) }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}
