package com.eggman.backstage.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.ui.NumberSetting
import com.eggman.backstage.ui.SettingToggle
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.SettingBlock

@Composable
internal fun GlobalInstructionsSection(store: BackstageSettingsStore) {
    var instructions by remember(store) { mutableStateOf(store.effectiveGlobalInstructions()) }
    SettingsSection("Global instructions", "Shared by Backstage and all omp sessions. The Android environment guide always stays active in omp.") {
        BackstageTextField(instructions, { instructions = it }, Modifier.fillMaxWidth(), minLines = 5,
            maxLines = 14, label = { Text("Global instructions") })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { store.globalInstructions = instructions; instructions = store.effectiveGlobalInstructions() }) { Text("Save") }
            TextButton(onClick = { store.globalInstructions = ""; instructions = store.effectiveGlobalInstructions() }) { Text("Reset to default") }
        }
        Text("Saved changes apply to the next Backstage task. Termux checks about every 8 seconds: provider/model/MCP changes apply live, skills load on the next turn/session, and global instructions apply when an omp session restarts.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun StandingInstructions(store: BackstageSettingsStore) {
    var instructions by remember { mutableStateOf(store.customInstructions) }
    BackstageTextField(instructions, { instructions = it.take(CoreSettingsStore.MAX_INSTRUCTIONS); store.customInstructions = instructions },
        Modifier.fillMaxWidth(), minLines = 3, label = { Text("Your standing instructions") },
        supportingText = { Text("Applied to every task, e.g. \"Reply in English. Never buy anything. Use Firefox for the web.\"") })
}

@Composable
internal fun AgentWorkflowSettings(store: BackstageSettingsStore) {
    SettingToggle("Plan Mode", "Writes a checklist first and works through it step by step", { store.planMode }) { store.planMode = it }
    NumberSetting("Safety limit: actions per task (20–200)", store.maxSteps, Modifier.fillMaxWidth()) { store.maxSteps = it }
    TimeLimitSetting(store)
    NumberSetting("Chat history: chats kept (5–500)", store.chatThreadsMax, Modifier.fillMaxWidth()) { store.chatThreadsMax = it }
    var target by remember { mutableStateOf(store.defaultTarget) }
    SettingBlock("Where the agent works", when (target) {
        Target.DESKTOP -> "Gated to the DeX desktop: the agent only operates apps there (mini window or background) and never touches your phone screen. The chat's DeX desktop / Phone / Auto chips (in the app and in the popup chat) change this same choice; a message that says \"on my phone\" or \"on DeX\" goes there."
        Target.PHONE -> "The agent operates apps on your phone screen."
        Target.HIDDEN -> "The agent opens apps on a phone-sized screen of its own, so the phone and the desktop stay free. Watch and touch it in the chat, pop it out, or tap + there to open more."
        Target.AUTO -> "Advanced: desktop when available, the phone screen otherwise or when a request refers to it."
    }) {
        ChoiceGroup(targetChoices().map { it to targetLabel(it) }, target, {
            target = it
            store.defaultTarget = it
            com.eggman.backstage.shell.ShellLifecycle.onTargetChosen(it)
        })
    }
    SettingToggle("Fast mode", "Shorter waits for the screen to settle after each action and no cursor lead (the cursor still glides). " +
        "Turn off if an app reacts slowly and the agent acts on screens that are still changing.",
        { store.fastMode }) { store.fastMode = it }
}

@Composable
internal fun SafetySettings(store: BackstageSettingsStore, showAdbCommands: Boolean) {
    SettingToggle("Confirm before irreversible actions", "Sending, posting, buying, deleting or calling waits for your approval",
        { store.confirmActions }) { store.confirmActions = it }
    var unattended by remember { mutableStateOf(store.nonInteractiveConfirm) }
    SettingBlock("When nobody can confirm", unattendedDetail(unattended)) {
        ChoiceGroup(UNATTENDED_ORDER.map { it to unattendedLabel(it) }, unattended, { unattended = it; store.nonInteractiveConfirm = it })
    }
    if (showAdbCommands) {
        val adbAutoApprove by rememberAdbAutoApprove(store)
        val adbAvailable = if (PLAY_DISTRIBUTION) true else rememberAdbAvailable().value
        SettingBlock("ADB commands", when {
            PLAY_DISTRIBUTION && adbAutoApprove -> "Backstage-play-agent asks its owner to approve each command."
            PLAY_DISTRIBUTION -> "Backstage asks first. Backstage-play-agent then asks its owner to approve the command and runs it as the shell user."
            adbAutoApprove -> "Commands run without asking, as the shell user. Anything the agent decides to run — uninstalling apps, changing system settings — happens immediately."
            else -> "The agent can run ADB shell commands (install, uninstall, pm, am, settings …) through Stellar, Shizuku or Dextop's wireless debugging. You approve each command."
        }) {
            ChoiceGroup(listOf(false to "Ask each time", true to "Auto"), adbAutoApprove, { store.adbAutoApprove = it })
            if (!adbAvailable) Text("Needs Stellar, Shizuku or Dextop wireless debugging.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
    SettingToggle("Remote callers may use the phone screen", "MCP clients and the broadcast API stay on the DeX desktop unless this is on",
        { store.externalPhoneControl }) { store.externalPhoneControl = it }
}

@Composable
internal fun ScreenSettings(store: BackstageSettingsStore) {
    SettingToggle("Vision", "Send screenshots to the model when the element list is not enough", { store.vision }) { store.vision = it }
    SettingBlock("Screenshots", "Lower values send fewer tokens to the provider; higher ones help with small text.") {
        NumberSetting("JPEG quality (30-100)", store.screenshotQuality, Modifier.fillMaxWidth()) { store.screenshotQuality = it }
        NumberSetting("Scale in % (10-100)", store.screenshotScale, Modifier.fillMaxWidth()) { store.screenshotScale = it }
    }
    SettingToggle("Show agent cursor", "An animated pointer shows where the agent taps, types and scrolls (never in its own screenshots, never catches touches)",
        { store.showAgentCursor }) { store.showAgentCursor = it }
    SettingToggle("Fresh desktop for automations", "Scheduled, Tasker, broadcast and MCP runs restart a running desktop first, " +
        "so they start on a clean screen with no windows left from earlier work (unsaved work in desktop apps is lost)",
        { store.freshDesktopForAutomation }) { store.freshDesktopForAutomation = it }
    var fast by remember(store) { mutableStateOf(store.fastMode) }
    DisposableEffect(store) {
        val stop = store.observe { if (it == "fast_mode") fast = store.fastMode }
        onDispose { stop() }
    }
    var lead by remember { mutableStateOf(store.agentCursorLeadMs) }
    SettingBlock(if (fast) "Cursor leads each action by (not in fast mode)" else "Cursor leads each action by") {
        ChoiceGroup(listOf(0, 100, 200, 400).map { it to if (it == 0) "No delay" else "$it ms" }, lead, { lead = it; store.agentCursorLeadMs = it })
    }
}

@Composable
private fun TimeLimitSetting(store: BackstageSettingsStore) {
    var minutes by remember { mutableStateOf(store.taskTimeLimitMin) }
    val choices = (com.eggman.backstage.ui.TimeLimitChoices.options + minutes).distinct().sorted()
    SettingBlock("Time limit per task", com.eggman.backstage.ui.TimeLimitChoices.summary(minutes)) {
        ChoiceGroup(choices.map { it to com.eggman.backstage.ui.TimeLimitChoices.label(it) }, minutes, { store.taskTimeLimitMin = it; minutes = store.taskTimeLimitMin })
    }
}

/** DeX desktop first: it is the default, gated target. */
internal val TARGET_ORDER = listOf(Target.DESKTOP, Target.PHONE, Target.HIDDEN, Target.AUTO)

internal fun targetChoices(): List<Target> = TARGET_ORDER.filter {
    it != Target.HIDDEN || (!PLAY_DISTRIBUTION &&
        com.eggman.backstage.host.DesktopHosts.current is com.eggman.backstage.host.HiddenScreenHost)
}

internal val UNATTENDED_ORDER = listOf(NonInteractiveConfirm.DENY, NonInteractiveConfirm.ALLOW_IF_REQUESTED, NonInteractiveConfirm.ALLOW)

internal fun unattendedLabel(c: NonInteractiveConfirm): String = when (c) {
    NonInteractiveConfirm.DENY -> "Deny"
    NonInteractiveConfirm.ALLOW_IF_REQUESTED -> "Ask in a notification"
    NonInteractiveConfirm.ALLOW -> "Allow"
}

internal fun unattendedDetail(c: NonInteractiveConfirm): String = when (c) {
    NonInteractiveConfirm.DENY -> "Tasks from schedules, automations and MCP clients are refused any step that needs your approval."
    NonInteractiveConfirm.ALLOW_IF_REQUESTED -> "The question waits in a notification (answering needs an unlocked phone); no answer in time counts as no."
    NonInteractiveConfirm.ALLOW -> "Ordinary confirmations are approved automatically. Texts, calls and other irreversible actions still ask in a notification."
}

internal fun targetLabel(t: Target): String = when (t) {
    Target.DESKTOP -> "DeX desktop"
    Target.PHONE -> "Phone"
    Target.HIDDEN -> "Per-app screen"
    Target.AUTO -> "Auto"
}
