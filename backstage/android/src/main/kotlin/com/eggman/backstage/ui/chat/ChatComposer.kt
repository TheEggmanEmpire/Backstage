package com.eggman.backstage.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION
import com.eggman.backstage.agent.SessionStop
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.Choice
import com.eggman.backstage.ui.ChoiceMenu
import com.eggman.backstage.ui.Composer
import com.eggman.backstage.ui.StatusText
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.Emphasis
import com.eggman.backstage.ui.components.OptionToggle
import com.eggman.backstage.ui.minichat.MiniChatModel
import com.eggman.backstage.ui.settings.rememberAdbAutoApprove
import com.eggman.backstage.ui.settings.rememberAdbAvailable
import com.eggman.backstage.ui.settings.targetChoices
import com.eggman.backstage.ui.settings.targetLabel

/** What each target does, read by TalkBack (and documented in the user guide). */
internal fun targetDescription(t: Target): String = when (t) {
    Target.DESKTOP -> "DeX desktop: the agent works on the DeX desktop, never on your phone screen"
    Target.PHONE -> "Phone: the agent works on your phone's own screen"
    Target.HIDDEN -> "Per-app screen: the agent works on a screen of its own, which you can watch in the chat or pop out"
    Target.AUTO -> "Auto: the desktop when it runs, otherwise the phone"
}

internal const val CLEAR_TEXT = "Clear text"

internal const val PLAN_DESCRIPTION = "Plan: the agent writes a checklist first and works through it"

/**
 * Where the agent works: one shared current target ([com.eggman.backstage.entry.CurrentTarget]). Used by the in-app chat
 * and the popup's chat panel alike. [compact]: one button with a menu, where a wrapped row would push the text field away.
 */
@Composable
internal fun ChatTargetRow(vm: AgentViewModel, modifier: Modifier = Modifier, compact: Boolean = false) {
    val target by vm.target.collectAsState()
    Box(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        if (compact) ChoiceMenu("Works on", targetChoices().map { Choice(it, targetLabel(it), targetDescription(it).substringAfter(": ").replaceFirstChar(Char::uppercase)) }, target, vm::setTarget)
        else ChoiceGroup(targetChoices().map { it to targetLabel(it) }, target, vm::setTarget, describe = ::targetDescription)
    }
}

/**
 * The composer: one rounded surface with the files of the message on top, the text field, and below it the options of the next
 * message (Plan, ADB auto) with microphone, send, and pause/stop at the end. [onStopAgent] (the popup chat): a "Stop the
 * agent" button that stops the running task and the queue whenever the agent is busy, and send stays available (text goes
 * to the running task).
 */
@Composable
internal fun ChatInputRow(
    vm: AgentViewModel,
    state: AgentState,
    onMic: () -> Unit,
    onStopAgent: (() -> Unit)? = null,
    fieldModifier: Modifier = Modifier,
) {
    val draft by vm.draft.collectAsState()
    val listening by vm.listening.collectAsState()
    val partial by vm.partial.collectAsState()
    val thread by vm.threadId.collectAsState()
    val current = ChatTasks.shown(state, thread)
    val focus = remember { FocusRequester() }
    val focusTicks by vm.composerFocus.collectAsState()
    // A reopened thread: the field is ready to continue it (the keyboard may open).
    LaunchedEffect(focusTicks) { if (focusTicks > 0) runCatching { focus.requestFocus() } }
    Surface(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp), RoundedCornerShape(28.dp),
        MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(4.dp)) {
            DraftFilesRow(vm)
            TextField(
                value = partial.takeIf { listening } ?: draft,
                onValueChange = vm::updateDraft,
                modifier = fieldModifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Message to the agent" },
                trailingIcon = if (draft.isNotEmpty() && !listening) {
                    { ActionButton(Icons.Rounded.Clear, CLEAR_TEXT, vm::clearDraft) }
                } else null,
                placeholder = { Text(Composer.placeholder(Composer.mode(current), listening)) },
                maxLines = if (onStopAgent != null) 3 else 5,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                MessageOptions(vm, Modifier.weight(1f))
                ActionButton(Icons.Rounded.Mic, if (listening) "Stop listening" else "Voice input", onMic,
                    emphasis = if (listening) Emphasis.DANGER else Emphasis.PLAIN)
                SendButtons(vm, state, current, draft, onStopAgent)
            }
        }
    }
}

/** The switches that belong to messages. */
@Composable
private fun MessageOptions(vm: AgentViewModel, modifier: Modifier) {
    val planOverride by vm.planOverride.collectAsState()
    val adbAutoApprove by rememberAdbAutoApprove(vm.settings)
    val adbAvailable by rememberAdbAvailable()
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val plan = planOverride ?: vm.settings.planMode
        OptionToggle("Plan", plan, { vm.setPlanOverride(!plan) }, Icons.Outlined.Checklist, description = PLAN_DESCRIPTION)
        if (adbAvailable) OptionToggle("ADB auto", adbAutoApprove, { vm.settings.adbAutoApprove = !adbAutoApprove }, Icons.Outlined.Terminal,
            description = if (PLAY_DISTRIBUTION) "ADB auto: approve in Backstage-play-agent" else "ADB auto: run shell commands without asking")
    }
}

@Composable
private fun SendButtons(vm: AgentViewModel, state: AgentState, current: TaskSnapshot?, draft: String, onStopAgent: (() -> Unit)?) {
    val question = current?.question?.takeIf { current.status == TaskStatus.WAITING_FOR_USER }
    if (onStopAgent == null && StatusText.isActive(current) && question == null && draft.isBlank()) {
        val paused = current?.paused == true
        if (current?.status == TaskStatus.RUNNING) ActionButton(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
            if (paused) "Resume task" else "Pause task", vm::togglePause, emphasis = Emphasis.TONAL)
        ActionButton(Icons.Rounded.Stop, "Stop task", vm::stop, emphasis = Emphasis.DANGER)
    } else {
        val resume = Composer.mode(current) == Composer.Mode.RESUME
        ActionButton(if (resume) Icons.Rounded.PlayArrow else Icons.AutoMirrored.Rounded.Send, if (resume) "Resume with this instruction" else "Send",
            { vm.send(fromVoice = false, shownTask = current) }, emphasis = Emphasis.FILLED, enabled = draft.isNotBlank())
    }
    if (onStopAgent != null && SessionStop.agentActive(state)) ActionButton(Icons.Rounded.Stop, MiniChatModel.STOP_LABEL, onStopAgent, emphasis = Emphasis.DANGER)
}
