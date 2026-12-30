package com.eggman.backstage.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.eggman.backstage.ui.SettingToggle
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.SettingBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun DesktopPopupSettings(store: BackstageSettingsStore) {
    SettingsSection(
        "Desktop popup",
        "How the desktop shows while you use other apps: a floating popup window (like a video), or nothing at all " +
            "while it keeps running in the background. Inside Backstage it plays on the start screen.",
    ) {
        SettingToggle("Pop out when leaving the app", "The running desktop comes back as the popup whenever you leave " +
            "Backstage, also after you sent it to the background. So does a per-app screen when it is the only one open and " +
            "you work with per-app screens", { store.popOutOnLeave }) { store.popOutOnLeave = it }
        SettingToggle("Start desktop when Backstage opens", "Opening Backstage starts the desktop on the start screen " +
            "when it is not running", { store.startDesktopOnOpen }) { store.startDesktopOnOpen = it }
        com.eggman.backstage.ui.desktop.MiniShapeChips()
        (com.eggman.backstage.host.DesktopHosts.current as? com.eggman.backstage.host.DesktopHostExtras)?.let { extras ->
            var lockedKey by remember { mutableStateOf(0) }
            val lockedScope = rememberCoroutineScope()
            SettingToggle(
                "Keep the desktop running while locked",
                "Lets tasks, schedules and automations use the desktop while the phone is locked. Desktop apps then " +
                    "stay awake and are not covered by your lock screen, so anything that can reach the desktop (the " +
                    "agent, MCP clients) can use them without your unlock. Applies when the desktop starts; a task " +
                    "started while locked restarts a desktop that was started before.",
                { runCatching { extras.runWhileLocked() }.getOrDefault(false) },
            ) { on ->
                runCatching { extras.setRunWhileLocked(on) }
                // Waking the desktop's own display group needs TURN_SCREEN_ON (granted through the shell).
                if (on) lockedScope.launch(kotlinx.coroutines.Dispatchers.Default) { runCatching { extras.ensureDesktopWakePermission() } }
                lockedKey++
            }
            LockedModeRow(extras, lockedKey)
            DesktopFocusSetting(extras)
        }
    }
}

/** Own or shared desktop focus (shown only when the host can change it), plus the running desktop's actual mode. */
@Composable
private fun DesktopFocusSetting(extras: com.eggman.backstage.host.DesktopHostExtras) {
    var mode by remember { mutableStateOf(runCatching { extras.focusModeSetting() }.getOrNull()) }
    val running = remember { runCatching { extras.desktopFocusMode() }.getOrNull() }
    val current = mode ?: return
    SettingBlock("Desktop focus", DesktopFocusText.detail(current, running)) {
        ChoiceGroup(listOf(com.eggman.backstage.host.DesktopFocusPolicy.OWN, com.eggman.backstage.host.DesktopFocusPolicy.SHARED).map { it to DesktopFocusText.label(it) }, current, { m ->
            if (runCatching { extras.setFocusModeSetting(m) }.getOrDefault(false)) mode = runCatching { extras.focusModeSetting() }.getOrNull()
        })
    }
}

/** Wording of the desktop focus setting (pure, unit-tested). */
internal object DesktopFocusText {
    fun label(mode: String): String = when (mode) {
        com.eggman.backstage.host.DesktopFocusPolicy.SHARED -> "Shared"
        else -> "Own (recommended)"
    }

    fun detail(setting: String, running: String?): String = buildString {
        append(
            if (setting == com.eggman.backstage.host.DesktopFocusPolicy.SHARED) {
                "Shared: the desktop has no focus of its own. Typing on the desktop briefly takes the focus (and the keyboard) " +
                    "from the phone app you are using. Use it only if desktop apps do not react to keys with \"Own\"."
            } else {
                "Own: the desktop keeps a focus of its own, so the agent can type there while you keep using the phone."
            }
        )
        append(" Applies the next time the desktop starts.")
        when (running) {
            com.eggman.backstage.host.DesktopFocusPolicy.QUIET -> append(" Running desktop: own focus that never takes the phone's.")
            com.eggman.backstage.host.DesktopFocusPolicy.OWN -> append(" Running desktop: own focus.")
            com.eggman.backstage.host.DesktopFocusPolicy.SHARED -> append(" Running desktop: shared focus.")
        }
    }
}
