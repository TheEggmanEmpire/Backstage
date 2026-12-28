package com.eggman.backstage.ui.settings

import android.content.Context
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.update.AppUpdates

/** What the app's Settings list shows of the groups in [SettingsScreen], as plain maps for its method channel. */
object SettingsCatalog {
    private fun offered(context: Context): List<SettingsGroup> {
        val companion = currentCompanionSettings()
        return SettingsGroup.entries.filter {
            when (it) {
                SettingsGroup.DESKTOP -> DesktopHosts.current != null
                SettingsGroup.UPDATES -> AppUpdates.enabled(context)
                SettingsGroup.OMP -> !PLAY_DISTRIBUTION || CompanionSetting.OMP in companion
                else -> true
            }
        }
    }

    fun groups(context: Context): List<Map<String, String>> = offered(context).map {
        mapOf("id" to it.name, "area" to it.area.name, "title" to it.title, "subtitle" to it.subtitle)
    }

    /** Matches single settings by their public titles and descriptions; saved values are never searched. */
    fun search(context: Context, query: String): List<Map<String, String>> {
        if (query.isBlank()) return emptyList()
        val offered = offered(context)
        return SettingsSearch.search(query, SettingsSearch.mcpTools(McpToolChoices.all()), currentCompanionSettings())
            .filter { it.group in offered }
            .map {
                mapOf("group" to it.group.name, "groupTitle" to it.group.title, "title" to it.title,
                    "description" to it.description, "tools" to it.id.startsWith("mcp-tool:").toString(),
                    "screen" to if (it.title == "Skills") "skills" else "settings")
            }
    }
}
