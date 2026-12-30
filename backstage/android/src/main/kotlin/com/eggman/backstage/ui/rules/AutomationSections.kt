package com.eggman.backstage.ui.rules

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.rules.AutomationAccess
import com.eggman.backstage.rules.AutomationRules
import com.eggman.backstage.rules.AutomationStore
import com.eggman.backstage.rules.DeviceEventKind
import com.eggman.backstage.rules.DeviceEventTrigger
import com.eggman.backstage.rules.DeviceEvents
import com.eggman.backstage.rules.NotificationRule
import com.eggman.backstage.rules.RuleApproval
import com.eggman.backstage.rules.WordMatch
import com.eggman.backstage.ui.ChoiceMenu
import com.eggman.backstage.ui.components.BackstageSwitch
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.GroupHeading
import com.eggman.backstage.ui.components.ListRow
import com.eggman.backstage.ui.components.MenuEntry
import com.eggman.backstage.ui.components.MoreButton
import com.eggman.backstage.ui.components.SegmentedGroup
import com.eggman.backstage.ui.components.SettingBlock
import com.eggman.backstage.ui.schedule.NewButton
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@Composable
internal fun AutomationSections() {
    val context = LocalContext.current
    val store = remember(context) { AutomationStore.get(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val version by store.changes.collectAsState()
    val monitoringProblem by DeviceEvents.problem.collectAsState()
    var permissions by remember { mutableIntStateOf(0) }
    val changed = {
        permissions++
        DeviceEvents.refresh(context)
    }
    val nearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        changed()
        DeviceEvents.refresh(context, startService = true)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { changed() }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        changed()
        DeviceEvents.refresh(context, startService = true)
    }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) changed() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val canRead = remember(permissions, version) { AutomationAccess.notificationGranted(context) }
    val canPost = remember(permissions, version) { AutomationAccess.notificationsEnabled(context) }
    val rules = remember(version) { store.rules() }
    val events = remember(version) { store.events() }
    var ruleEdit by remember { mutableStateOf<NotificationRule?>(null) }
    var eventEdit by remember { mutableStateOf<DeviceEventTrigger?>(null) }
    var delete by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    Heading("Notification rules") {
        ruleEdit = NotificationRule(UUID.randomUUID().toString(), "", packages = emptyList(), instruction = "")
    }
    val approvalChannel = remember(permissions, version) {
        com.eggman.backstage.notify.Notifications.ruleApprovalAvailable(context)
    }
    SegmentedGroup {
        if (!canRead) ListRow("Needs notification access.", icon = Icons.Outlined.NotificationsOff) {
            TextButton(onClick = { openSettings(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                Text("Grant access")
            }
        }
        if (!canPost) SettingBlock(null, icon = Icons.Outlined.NotificationsOff) {
            Text("Approval and countdown controls need notifications.")
            Row {
                TextButton(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
                TextButton(onClick = {
                    openSettings(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("Settings") }
            }
        }
        if (canPost && !approvalChannel) {
            TextButton(onClick = {
                openSettings(context, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, com.eggman.backstage.notify.Notifications.RULE_CHANNEL))
            }) { Text("Enable automation approvals") }
        }
        if (rules.isEmpty()) Text("Start a task when a notification you choose arrives.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (rule in rules) {
            val problem = remember(permissions, version, rule) { AutomationAccess.ruleProblem(context, rule) }
            AutomationRow(
                name = rule.name, detail = "${rule.packages.joinToString()} · " +
                    if (rule.approval == RuleApproval.ASK) "Ask" else "Countdown ${rule.countdownSeconds} s",
                problem = problem, last = store.lastRun(rule.id, event = false), enabled = rule.enabled,
                toggle = { enabled -> store.save(rule.copy(enabled = enabled)) },
                edit = { ruleEdit = rule }, delete = { delete = rule.name to { store.deleteRule(rule.id) } },
                testLabel = "Run with the latest matching notification",
                test = { toast(context, AutomationRules.install(context).test(rule)) },
            )
        }

    }
    Heading("Device events") {
        eventEdit = DeviceEventTrigger(UUID.randomUUID().toString(), "", DeviceEventKind.CHARGING_STARTED, "")
    }
    SegmentedGroup {
        if (events.isEmpty()) Text("Start a task when the phone charges, connects or runs low.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        monitoringProblem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        for (trigger in events) {
            val problem = remember(permissions, version, trigger) { AutomationAccess.eventProblem(context, trigger) }
            AutomationRow(
                name = trigger.name,
                detail = when (trigger.kind) {
                    DeviceEventKind.BATTERY_BELOW -> "Battery below ${trigger.batteryPercent}%"
                    else -> trigger.kind.label
                },
                problem = problem, last = store.lastRun(trigger.id, event = true), enabled = trigger.enabled,
                toggle = { enabled ->
                    store.save(trigger.copy(enabled = enabled))
                    DeviceEvents.refresh(context, startService = true)
                },
                edit = { eventEdit = trigger },
                delete = { delete = trigger.name to { store.deleteEvent(trigger.id) } },
                testLabel = "Test run", test = { toast(context, DeviceEvents.test(context, trigger)) },
            )
        }
    }
    ruleEdit?.let { initial ->
        RuleEditor(initial, onDismiss = { ruleEdit = null }) { rule ->
            saveError { store.save(rule); ruleEdit = null }
        }
    }
    eventEdit?.let { initial ->
        val bonded = remember(permissions) { AutomationAccess.bondedDevices(context) }
        EventEditor(initial, bonded, onDismiss = { eventEdit = null },
            requestNearby = { nearby.launch(Manifest.permission.BLUETOOTH_CONNECT) },
            requestLocation = {
                if (!AutomationAccess.has(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
                    location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                } else openSettings(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            },
        ) { event ->
            saveError {
                store.save(event.copy(savedInUi = true))
                DeviceEvents.refresh(context, startService = true)
                eventEdit = null
            }
        }
    }
    delete?.let { (name, action) ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("Delete $name?") },
            confirmButton = { TextButton(onClick = { action(); delete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text("Cancel") } })
    }
}

@Composable
private fun Heading(title: String, add: () -> Unit) = GroupHeading(title, action = { NewButton(add) })

@Composable
private fun AutomationRow(
    name: String, detail: String, problem: String?, last: AutomationStore.Run?, enabled: Boolean,
    toggle: (Boolean) -> Unit, edit: () -> Unit, delete: () -> Unit, testLabel: String, test: () -> Unit,
) {
    val run = last?.let { "Last run ${DateFormat.getDateTimeInstance().format(Date(it.at))} · ${it.status}" } ?: "No runs yet"
    ListRow(name, detail = "$detail\n$run", problem = problem, onClick = edit, onClickLabel = "Edit") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackstageSwitch(enabled, toggle, Modifier.semantics { contentDescription = "$name on" })
            MoreButton("More for $name", listOf(
                listOf(MenuEntry("Edit", Icons.Outlined.Edit, onClick = edit), MenuEntry(testLabel, Icons.Rounded.PlayArrow, enabled = problem == null, onClick = test)),
                listOf(MenuEntry("Delete", Icons.Outlined.Delete, destructive = true, onClick = delete)),
            ))
        }
    }
}

@Composable
private fun RuleEditor(initial: NotificationRule, onDismiss: () -> Unit, save: (NotificationRule) -> String?) {
    var rule by remember(initial) { mutableStateOf(initial) }
    var packages by remember(initial) { mutableStateOf(initial.packages.joinToString(", ")) }
    var words by remember(initial) { mutableStateOf(initial.words.joinToString(", ")) }
    var countdown by remember(initial) { mutableStateOf(initial.countdownSeconds.toString()) }
    var cooldown by remember(initial) { mutableStateOf(initial.cooldownSeconds.toString()) }
    var cap by remember(initial) { mutableStateOf(initial.maxPerHour.toString()) }
    Editor("Notification rule", onDismiss, onSave = {
        save(rule.copy(packages = entries(packages), words = entries(words), countdownSeconds = countdown.toIntOrNull() ?: -1,
            cooldownSeconds = cooldown.toIntOrNull() ?: -1, maxPerHour = cap.toIntOrNull() ?: -1))
    }) {
        Field("Name", rule.name) { rule = rule.copy(name = it) }
        AppField(packages) { packages = it }
        Field("Sender (optional)", rule.sender) { rule = rule.copy(sender = it.trimStart()) }
        Field("Words or phrases, separated by commas (optional)", words) { words = it }
        Choice("Word match", rule.wordMatch, WordMatch.entries, { it.name.lowercase().replaceFirstChar(Char::uppercaseChar) }) {
            rule = rule.copy(wordMatch = it)
        }
        Field("Instruction", rule.instruction, multiline = true) { rule = rule.copy(instruction = it) }
        Choice("Target", rule.target, Target.entries, ::targetLabel) { rule = rule.copy(target = it) }
        AutomationAccess.targetProblem(rule.target)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Choice("Approval", rule.approval, RuleApproval.entries, { if (it == RuleApproval.ASK) "Ask" else "Countdown" }) {
            rule = rule.copy(approval = it)
        }
        if (rule.approval == RuleApproval.COUNTDOWN) Field("Countdown seconds (10–300)", countdown) { countdown = it }
        Field("Cooldown seconds per conversation", cooldown) { cooldown = it }
        Field("Maximum runs per hour", cap) { cap = it }
    }
}

/** Package names as text, with a searchable list of launchable apps to add from. */
@Composable
private fun AppField(packages: String, edit: (String) -> Unit) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val apps by androidx.compose.runtime.produceState(emptyList<com.eggman.backstage.exec.AppEntry>()) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.eggman.backstage.ui.settings.SettingsServices.launchableApps(context)
        }
    }
    val chosen = entries(packages)
    chosen.mapNotNull { pkg -> apps.firstOrNull { it.packageName == pkg }?.label }.takeIf { it.isNotEmpty() }
        ?.let { Text(it.joinToString(), style = MaterialTheme.typography.bodyMedium) }
    Field("Apps (package names, separated by commas)", packages, edit = edit)
    TextButton(onClick = { picking = !picking }) { Text(if (picking) "Close app list" else "Add an app") }
    if (picking) {
        Field("Search apps", query) { query = it }
        com.eggman.backstage.ui.settings.ModuleSettingsLogic.filterApps(apps, query).filterNot { it.packageName in chosen }.take(20).forEach { app ->
            TextButton(onClick = { edit((chosen + app.packageName).joinToString(", ")); picking = false; query = "" }) { Text(app.label) }
        }
    }
}

@Composable
private fun EventEditor(
    initial: DeviceEventTrigger, bonded: List<Pair<String, String>>, onDismiss: () -> Unit,
    requestNearby: () -> Unit, requestLocation: () -> Unit, save: (DeviceEventTrigger) -> String?,
) {
    val context = LocalContext.current
    var trigger by remember(initial) { mutableStateOf(initial) }
    var battery by remember(initial) { mutableStateOf(initial.batteryPercent.toString()) }
    Editor("Device event", onDismiss, onSave = {
        save(trigger.copy(batteryPercent = if (trigger.kind == DeviceEventKind.BATTERY_BELOW) battery.toIntOrNull() ?: 0 else 20))
    }) {
        Field("Name", trigger.name) { trigger = trigger.copy(name = it) }
        Choice("Event", trigger.kind, DeviceEventKind.entries, DeviceEventKind::label) {
            if (trigger.kind != it) trigger = trigger.copy(kind = it, device = "")
        }
        if (trigger.kind.wifi) {
            Field("Wi-Fi network name (blank for any)", trigger.device) { trigger = trigger.copy(device = it) }
            if (trigger.device.isNotBlank() && com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION) {
                AutomationAccess.eventProblem(context, trigger)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } else if (trigger.device.isNotBlank()) {
                Text("For a named network, grant precise location and choose Allow all the time in Android Settings.")
                TextButton(onClick = requestLocation) { Text("Location permissions") }
            }
        }
        if (trigger.kind.bluetooth) {
            if (!AutomationAccess.has(context, Manifest.permission.BLUETOOTH_CONNECT)) {
                TextButton(onClick = requestNearby) { Text("Allow Nearby devices") }
            } else if (bonded.isEmpty()) Text("Pair a Bluetooth device in Android Settings first.")
            else Choice("Paired Bluetooth device", trigger.device, bonded.map { it.first },
                { address -> bonded.firstOrNull { it.first == address }?.let { "${it.second} (${it.first})" } ?: "Select a device" }) {
                trigger = trigger.copy(device = it)
            }
        }
        if (trigger.kind == DeviceEventKind.BATTERY_BELOW) Field("Battery percent (1–100)", battery) { battery = it }
        Field("Instruction", trigger.instruction, multiline = true) { trigger = trigger.copy(instruction = it) }
        Choice("Target", trigger.target, Target.entries, ::targetLabel) { trigger = trigger.copy(target = it) }
        AutomationAccess.targetProblem(trigger.target)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun Editor(title: String, onDismiss: () -> Unit, onSave: () -> String?, fields: @Composable () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            fields()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = { error = onSave() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun Field(label: String, value: String, multiline: Boolean = false, edit: (String) -> Unit) {
    BackstageTextField(value, edit, modifier = Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !multiline,
        minLines = if (multiline) 3 else 1)
}

@Composable
private fun <T> Choice(label: String, value: T, options: List<T>, description: (T) -> String, choose: (T) -> Unit) {
    ChoiceMenu(label, options.map { com.eggman.backstage.ui.Choice(it, description(it), "") }, value, choose)
}

private fun targetLabel(target: Target): String = when (target) {
    Target.AUTO -> "Auto"
    Target.DESKTOP -> "Desktop"
    Target.PHONE -> "Phone"
    Target.HIDDEN -> "Per-app screen"
}

private fun entries(text: String) = text.split(',').map(String::trim).filter(String::isNotEmpty).distinct()
private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
private fun openSettings(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }.onFailure { toast(context, "Open Android Settings to grant access.") }
}

private fun saveError(save: () -> Unit): String? = try {
    save()
    null
} catch (e: IllegalArgumentException) {
    e.message ?: "Check the automation settings."
}
