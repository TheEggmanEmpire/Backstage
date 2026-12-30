package com.eggman.backstage.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.eggman.backstage.overlay.Overlay
import com.eggman.backstage.ui.SettingToggle
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.BackstageProgress
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.SettingBlock
import com.eggman.backstage.voice.VoskModelCatalog
import com.eggman.backstage.voice.WakePhrase
import com.eggman.backstage.voice.WakeWord
import kotlinx.coroutines.launch

@Composable
internal fun VoiceSection(store: BackstageSettingsStore) {
    val context = LocalContext.current
    val download by WakeWord.download.collectAsState()
    val status by WakeWord.status.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    var confirmModel by remember { mutableStateOf<com.eggman.backstage.voice.VoskModel?>(null) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++; WakeWord.refresh(context) }

    SettingsSection("Voice", "Push-to-talk uses Android's speech recogniser. The wake word runs fully on the phone with an open-source Vosk model.") {
        SettingToggle("Read replies aloud", "Speak results of voice commands", { store.speakReplies }) { store.speakReplies = it }
        SettingToggle("Prefer on-device recognition", "Keeps your voice on the phone when the recogniser supports it",
            { store.preferOnDeviceStt }) { store.preferOnDeviceStt = it }
        key(refresh) {
            val model = WakeWord.selectedModel(context)
            val installed = WakeWord.installer(context).isInstalled(model)
            ToggleRow("Wake word", "Say the phrase, then your command. Works with only a small notification — no bubble needed.",
                store.wakeWordEnabled) { on ->
                store.wakeWordEnabled = on
                if (on && !WakeWord.micGranted(context)) mic.launch(Manifest.permission.RECORD_AUDIO)
                if (on && !installed) confirmModel = model
                WakeWord.refresh(context)
                refresh++
            }
            Text("Status: $status", style = MaterialTheme.typography.bodySmall)
            var phrase by remember { mutableStateOf(store.wakePhrase) }
            BackstageTextField(phrase, { phrase = it }, Modifier.fillMaxWidth(), label = { Text("Wake phrase") }, singleLine = true,
                supportingText = { Text("Use common words in the model's language, e.g. \"hey computer\"") })
            val problems = WakePhrase.validate(phrase)
            problems.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (phrase != store.wakePhrase && problems.isEmpty()) TextButton(onClick = {
                store.wakePhrase = phrase
                // Restart so the notification and the listener use the new phrase.
                WakeWord.restart(context)
            }) { Text("Save phrase") }
            // The recogniser only knows words of its model's language: "backstage" is an English word.
            if (!model.id.contains("-en-") && WakePhrase.normalize(phrase) == WakePhrase.normalize(CoreSettingsStore.DEFAULT_WAKE_PHRASE)) {
                Text("The ${model.language} model may not know \"${phrase}\". Choose a phrase of everyday ${model.language} words.",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            val installer = WakeWord.installer(context)
            SettingBlock("Speech model") {
                ChoiceGroup(VoskModelCatalog.models.map { it.id to it.language + if (installer.isInstalled(it)) " ✓" else "" }, model.id, { id ->
                    val chosen = VoskModelCatalog.models.first { it.id == id }
                    store.wakeModelId = id
                    // A running listener keeps its loaded model until restarted.
                    if (installer.isInstalled(chosen)) WakeWord.restart(context) else confirmModel = chosen
                    refresh++
                })
            }
            when (val d = download) {
                is WakeWord.DownloadState.Running -> {
                    BackstageProgress(Modifier.fillMaxWidth(), if (d.total > 0) d.done.toFloat() / d.total else 0f)
                    TextButton(onClick = WakeWord::cancelDownload) { Text("Cancel download") }
                }
                is WakeWord.DownloadState.Failed -> Text("Download failed: ${d.message}", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                else -> Unit
            }
            if (installed) TextButton(onClick = { WakeWord.installer(context).delete(model); refresh++; WakeWord.refresh(context) }) {
                Text("Delete ${model.language} model (${model.sizeLabel})")
            }
            SettingToggle("Pause while the screen is off", "Saves battery; say the phrase after waking the phone",
                { store.wakePauseWhenScreenOff }) { store.wakePauseWhenScreenOff = it; WakeWord.refresh(context) }
            SettingToggle("Pause while the phone is locked",
                "Recommended. While locked, the wake word only accepts \"stop\": tasks, answers and spoken replies need an unlocked phone",
                { store.wakePauseWhenLocked }) { store.wakePauseWhenLocked = it; WakeWord.refresh(context) }
            SettingToggle("Only while charging", "Listen only when the phone is plugged in", { store.wakeOnlyWhileCharging }) {
                store.wakeOnlyWhileCharging = it; WakeWord.refresh(context)
            }
        }
    }
    confirmModel?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmModel = null },
            title = { Text("Download speech model?") },
            text = {
                Text("${m.language} model, ${m.sizeLabel}, from alphacephei.com (Vosk project, ${m.license}). " +
                    "It is checked against a known size and SHA-256 and stored privately in the app. Wi-Fi recommended.")
            },
            confirmButton = { TextButton(onClick = { WakeWord.startDownload(context, m); confirmModel = null }) { Text("Download") } },
            dismissButton = { TextButton(onClick = { confirmModel = null }) { Text("Not now") } },
        )
    }
}

@Composable
internal fun BubbleSection(store: BackstageSettingsStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(store.bubbleEnabled) }
    var note by remember { mutableStateOf<String?>(null) }
    SettingsSection("Floating bubble", "A small button over other apps that shows the agent's progress. Tap it for the chat (the same as the desktop popup's chat), long-press to speak a task, drag it onto the X at the bottom to hide it.") {
        var dismissed by remember { mutableStateOf(Overlay.dismissed(context)) }
        ToggleRow("Show the bubble", null, enabled) { on ->
            enabled = on
            store.bubbleEnabled = on
            if (on) {
                Overlay.setDismissed(context, false)
                dismissed = false
            }
            if (on && !Overlay.canDraw(context)) {
                scope.launch {
                    if (!Overlay.grantPrivileged(context)) {
                        note = "Allow \"Display over other apps\" for Backstage, then come back."
                        context.startActivity(Overlay.permissionIntent(context))
                    }
                    Overlay.refresh(context)
                }
            } else Overlay.refresh(context)
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (enabled && dismissed) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Hidden: you dragged it away.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { Overlay.show(context); dismissed = false }) { Text("Show it again") }
        }
        var display by remember { mutableStateOf(store.resultDisplay) }
        SettingBlock("When a task ends") {
            ChoiceGroup(listOf(ResultDisplay.EXPANDED to "Open the chat with the result", ResultDisplay.COMPACT to "Notification only"), display,
                { display = it; store.resultDisplay = it })
        }
        SettingToggle("Close the result after 5 seconds", null, { store.resultAutoDismiss }) { store.resultAutoDismiss = it }
        SettingToggle("Result notifications", "Notify when tasks started outside the app finish", { store.notifyResults }) { store.notifyResults = it }
        Text("The bubble hides itself while the agent takes screenshots of your phone screen.", style = MaterialTheme.typography.bodySmall)
    }
}
