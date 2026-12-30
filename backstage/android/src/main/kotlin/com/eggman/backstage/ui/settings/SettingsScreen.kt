package com.eggman.backstage.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.host.hidden
import com.eggman.backstage.ui.PageBody
import com.eggman.backstage.ui.PageHeader
import com.eggman.backstage.ui.icon

/** Hooks the orchestrator wires to the core (MCP server restart etc.). */
object SettingsHooks {
    /** Called after MCP enable/port/LAN/token changes so the core can restart its server. */
    @Volatile
    var mcpConfigChanged: (() -> Unit)? = null
}

/**
 * One group of the app's Settings. In a narrow window its list, with search, is the Settings page and [onBack] returns to
 * it. In a wide one the menu beside the page is that list: without [showBack] the title row has the [menu] button, or
 * nothing while the menu is open.
 */
@Composable
internal fun SettingsScreen(
    store: BackstageSettingsStore,
    group: SettingsGroup,
    onBack: () -> Unit,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSkills: () -> Unit = {},
    revealMcpTools: Boolean = false,
    menu: (@Composable () -> Unit)? = null,
    showBack: Boolean = true,
) {
    val companionSettings = availableCompanionSettings()
    val adbAvailable = !PLAY_DISTRIBUTION || CompanionSetting.SHELL in companionSettings
    val skillScriptsAvailable = !PLAY_DISTRIBUTION || CompanionSetting.SKILL_SCRIPTS in companionSettings
    val ompAvailable = !PLAY_DISTRIBUTION || CompanionSetting.OMP in companionSettings
    androidx.compose.runtime.LaunchedEffect(ompAvailable, group) {
        if (!ompAvailable && group == SettingsGroup.OMP) onBack()
    }
    Column(modifier.fillMaxSize()) {
        PageHeader(group.title, onBack.takeIf { showBack }, menu, group.icon)
        androidx.compose.runtime.key(group) {
            PageBody(Modifier.weight(1f)) {
                Text(group.subtitle, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SettingsPage(group) {
                    when (group) {
                        SettingsGroup.MODEL -> ProviderSection(store)
                        SettingsGroup.INSTRUCTIONS -> {
                            SettingsSection(group.title) { StandingInstructions(store) }
                            GlobalInstructionsSection(store)
                            RulesSection(store)
                            MemorySection(store)
                            SkillsSection(onOpenSkills)
                        }
                        SettingsGroup.AGENT -> SettingsSection(group.title) { AgentWorkflowSettings(store) }
                        SettingsGroup.SAFETY -> {
                            SettingsSection(group.title) { SafetySettings(store, adbAvailable) }
                            if (skillScriptsAvailable) SkillScriptsSettingsSection(store)
                        }
                        SettingsGroup.SCREEN -> SettingsSection(group.title) { ScreenSettings(store) }
                        SettingsGroup.DESKTOP -> {
                            DesktopPopupSettings(store)
                            if (!com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION && com.eggman.backstage.host.DesktopHosts.hidden() != null) AppScreenSettings(store)
                        }
                        SettingsGroup.ACCESSIBILITY -> {
                            AccessibilitySection(store)
                            ModulesSection(store)
                        }
                        SettingsGroup.VOICE -> VoiceSection(store)
                        SettingsGroup.LINUX -> {
                            LinuxToolsSection(store)
                            FolderRulesSection(store)
                            BrowserSection(store)
                        }
                        SettingsGroup.COMPUTERS -> { ComputersSection(store); AdbDevicesSection(store) }
                        SettingsGroup.BUBBLE -> BubbleSection(store)
                        SettingsGroup.CONNECTIONS -> {
                            LocalMcpSection(store)
                            McpSection(store, revealMcpTools)
                            RemoteMcpSection(store)
                        }
                        SettingsGroup.AUTOMATION -> AutomationSection(store)
                        SettingsGroup.OMP -> if (ompAvailable) DistributionOmpSettingsSection(store)
                        SettingsGroup.UPDATES -> SettingsSection(SettingsGroup.UPDATES.title) { com.eggman.backstage.update.UpdatesSection() }
                        SettingsGroup.ABOUT -> BackupSetupSettings(onOpenSetup)
                    }
                }
            }
        }
    }
}
