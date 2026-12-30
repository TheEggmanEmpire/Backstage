package com.eggman.backstage.ui.schedule

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlarmOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.schedule.Repeat
import com.eggman.backstage.schedule.ScheduleMath
import com.eggman.backstage.schedule.ScheduledTask
import com.eggman.backstage.schedule.Schedules
import com.eggman.backstage.ui.NumberSetting
import com.eggman.backstage.ui.PageBody
import com.eggman.backstage.ui.PageHeader
import com.eggman.backstage.ui.components.BackstageSwitch
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.GroupHeading
import com.eggman.backstage.ui.components.ListRow
import com.eggman.backstage.ui.components.MenuEntry
import com.eggman.backstage.ui.components.MoreButton
import com.eggman.backstage.ui.components.MultiChoiceGroup
import com.eggman.backstage.ui.components.SegmentedGroup
import com.eggman.backstage.ui.onboarding.AndroidPermissionProbe
import com.eggman.backstage.ui.settings.targetLabel
import java.text.DateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date

@Composable
fun ScheduleScreen(modifier: Modifier = Modifier, menu: (@Composable () -> Unit)? = null) {
    val context = LocalContext.current
    val engine = remember { Schedules.engine(context) }
    var version by remember { mutableIntStateOf(0) }
    val tasks = remember(version) { engine.list() }
    var editing by remember { mutableStateOf<ScheduledTask?>(null) }
    val exact = remember(version) { Schedules.canScheduleExact(context) }

    Column(modifier.fillMaxSize()) {
        PageHeader("Automate", menu = menu)
        PageBody(Modifier.weight(1f)) {
            QuickActionsSection()
            GroupHeading("Scheduled tasks", action = {
                NewButton {
                    editing = ScheduledTask(id = engine.newId(), prompt = "", minuteOfDay = 8 * 60,
                        onceAtMs = System.currentTimeMillis() + 60 * 60 * 1000L)
                }
            })
            SegmentedGroup {
                if (!exact) ListRow("Exact alarms are off", detail = "Android may start scheduled tasks a few minutes late.", icon = Icons.Outlined.AlarmOff) {
                    TextButton(onClick = { context.startActivity(AndroidPermissionProbe.exactAlarmSettings(context)) }) { Text("Allow") }
                }
                if (tasks.isEmpty()) Text("Run the agent on a timetable, e.g. \"Every weekday at 8:00 summarise my unread email\".",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                tasks.forEach { t -> ScheduleRow(context, t, onEdit = { editing = t }, onChanged = { version++ }) }
            }
            com.eggman.backstage.ui.rules.AutomationSections()
            com.eggman.backstage.ui.routines.RoutinesSection()
        }
    }
    editing?.let { t ->
        ScheduleEditor(t, onDismiss = { editing = null }, onSave = { saved ->
            // Returns an error to show in the editor, or null when stored.
            try {
                // Saved by the user in the editor, so the instruction is theirs (also when the agent first wrote it).
                engine.upsert(saved.copy(source = com.eggman.backstage.schedule.ScheduledTask.SOURCE_UI), checkConflicts = true)
                editing = null
                version++
                null
            } catch (e: com.eggman.backstage.schedule.ScheduleEngine.ConflictException) {
                e.message
            }
        })
    }
}

@Composable
private fun ScheduleRow(context: Context, t: ScheduledTask, onEdit: () -> Unit, onChanged: () -> Unit) {
    val engine = Schedules.engine(context)
    val zone = ZoneId.systemDefault()
    var confirmDelete by remember { mutableStateOf(false) }
    var rowError by remember { mutableStateOf<String?>(null) }
    // Live countdown: re-read the clock every 30 s while the card is on screen.
    val now by androidx.compose.runtime.produceState(System.currentTimeMillis()) {
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            value = System.currentTimeMillis()
        }
    }
    val next = t.nextAtMs?.let {
        "Next: " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) +
            " (" + ScheduleMath.countdown(it, now) + ")"
    }
    val last = t.lastStatus?.let { "Last: ${it.lowercase()}" + (t.lastResult?.let { r -> " — ${r.take(120)}" } ?: "") }
    ListRow(t.label, onClick = onEdit, onClickLabel = "Edit", problem = rowError, detailLines = 6,
        detail = listOfNotNull(ScheduleMath.describe(t, zone, LocalConfiguration.current.locales[0]) + " · " + t.target.name.lowercase(), next, last).joinToString("\n")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackstageSwitch(t.enabled, {
                rowError = try {
                    engine.setEnabled(t.id, it)
                    null
                } catch (e: com.eggman.backstage.schedule.ScheduleEngine.ConflictException) {
                    e.message
                }
                onChanged()
            }, Modifier.semantics { contentDescription = "${t.label} on" })
            MoreButton("More for ${t.label}", listOf(
                listOf(MenuEntry("Run now", Icons.Rounded.PlayArrow) {
                    val msg = Schedules.runNow(context, t.id, manual = true)
                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                    onChanged()
                }, MenuEntry("Edit", Icons.Outlined.Edit, onClick = onEdit)),
                listOf(MenuEntry("Delete", Icons.Outlined.Delete, destructive = true) { confirmDelete = true }),
            ))
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete scheduled task?") },
        text = { Text("\"${t.label}\" will no longer run.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; engine.delete(t.id); onChanged() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

private enum class RepeatKind(val label: String) { ONCE("Once"), DAILY("Daily"), WEEKLY("Weekly"), INTERVAL("Interval"), CRON("Cron") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditor(initial: ScheduledTask, onDismiss: () -> Unit, onSave: (ScheduledTask) -> String?) {
    val zone = ZoneId.systemDefault()
    val context = LocalContext.current
    var cronText by remember {
        mutableStateOf(com.eggman.backstage.schedule.ScheduleCron.of(initial, zone)?.takeIf { it != "ONCE" } ?: "0 8 * * 1-5")
    }
    var prompt by remember { mutableStateOf(initial.prompt) }
    var target by remember { mutableStateOf(initial.target) }
    var kind by remember {
        mutableStateOf(when (initial.repeat) {
            Repeat.Once -> RepeatKind.ONCE; Repeat.Daily -> RepeatKind.DAILY
            is Repeat.Weekly -> RepeatKind.WEEKLY; is Repeat.Interval -> RepeatKind.INTERVAL
        })
    }
    var days by remember { mutableStateOf((initial.repeat as? Repeat.Weekly)?.days ?: setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)) }
    var intervalMin by remember { mutableIntStateOf((initial.repeat as? Repeat.Interval)?.minutes ?: 60) }
    val onceLocal = Instant.ofEpochMilli(initial.onceAtMs).atZone(zone)
    var dayOffset by remember { mutableIntStateOf(maxOf(0, (onceLocal.toLocalDate().toEpochDay() - LocalDate.now(zone).toEpochDay()).toInt())) }
    val startMinute = if (kind == RepeatKind.ONCE) onceLocal.hour * 60 + onceLocal.minute else initial.minuteOfDay
    // 12/24 h follows the system setting.
    val time = rememberTimePickerState(initialHour = startMinute / 60, initialMinute = startMinute % 60,
        is24Hour = android.text.format.DateFormat.is24HourFormat(context))
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }

    /** The task as edited, or an error text (invalid cron). */
    fun buildCron(): Result<ScheduledTask> = runCatching {
        val p = com.eggman.backstage.schedule.ScheduleSpec.parse(cronText, System.currentTimeMillis(), zone)
        initial.copy(prompt = prompt.trim(), target = target, repeat = p.repeat, minuteOfDay = p.minuteOfDay,
            onceAtMs = p.onceAtMs, anchorMs = p.anchorMs)
    }

    fun build(): ScheduledTask {
        if (kind == RepeatKind.CRON) buildCron().getOrNull()?.let { return it }
        val minute = time.hour * 60 + time.minute
        val repeat = when (kind) {
            RepeatKind.ONCE -> Repeat.Once
            RepeatKind.DAILY -> Repeat.Daily
            RepeatKind.WEEKLY -> Repeat.Weekly(days)
            RepeatKind.INTERVAL, RepeatKind.CRON -> Repeat.Interval(intervalMin)
        }
        val onceAt = LocalDate.now(zone).plusDays(dayOffset.toLong()).atTime(LocalTime.of(time.hour, time.minute)).atZone(zone).toInstant().toEpochMilli()
        val anchor = if (kind == RepeatKind.INTERVAL && initial.repeat !is Repeat.Interval) 0L else initial.anchorMs
        return initial.copy(prompt = prompt.trim(), target = target, repeat = repeat, minuteOfDay = minute, onceAtMs = onceAt, anchorMs = anchor)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.prompt.isEmpty()) "New scheduled task" else "Edit scheduled task") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackstageTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("What should the agent do?") }, minLines = 2)
                ChoiceGroup(Target.entries.map { it to targetLabel(it) }, target, { target = it })
                ChoiceGroup(RepeatKind.entries.map { it to it.label }, kind, { kind = it })
                when (kind) {
                    RepeatKind.ONCE -> {
                        val offsets = listOf(0 to "Today", 1 to "Tomorrow") +
                            if (dayOffset > 1) listOf(dayOffset to LocalDate.now(zone).plusDays(dayOffset.toLong()).toString()) else emptyList()
                        ChoiceGroup(offsets, dayOffset, { dayOffset = it })
                        TextButton(onClick = { dayOffset++ }) { Text("+1 day") }
                    }
                    RepeatKind.WEEKLY -> {
                        val locale = LocalConfiguration.current.locales[0]
                        MultiChoiceGroup(DayOfWeek.entries.map { it to it.getDisplayName(TextStyle.SHORT, locale) }, days, { days = it },
                            describe = { it.getDisplayName(TextStyle.FULL, locale) })
                    }
                    RepeatKind.INTERVAL -> NumberSetting("Every N minutes (≥ ${ScheduleMath.MIN_INTERVAL_MINUTES})", intervalMin, Modifier.fillMaxWidth()) {
                        intervalMin = it
                    }
                    RepeatKind.DAILY -> Unit
                    RepeatKind.CRON -> {
                        val parsed = buildCron()
                        BackstageTextField(cronText, { cronText = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text("Cron (minute hour day month weekday)") }, isError = parsed.isFailure,
                            supportingText = {
                                Text(parsed.exceptionOrNull()?.message ?: "e.g. 30 7 * * 1-5 (weekdays 07:30), */30 * * * *, 0 */2 * * *")
                            })
                    }
                }
                if (kind != RepeatKind.INTERVAL && kind != RepeatKind.CRON) TimePicker(state = time)
                // Next-run preview.
                val preview = runCatching {
                    val t = build()
                    val anchored = if (t.repeat is Repeat.Interval && t.anchorMs == 0L) t.copy(anchorMs = System.currentTimeMillis()) else t
                    ScheduleMath.nextFire(anchored.copy(enabled = true), System.currentTimeMillis(), zone)
                }.getOrNull()
                if (preview != null) Text("Next run: " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(preview)),
                    style = MaterialTheme.typography.bodySmall)
                errors.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text("Scheduled runs cannot ask you questions; they stop and report instead.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val cronError = if (kind == RepeatKind.CRON) buildCron().exceptionOrNull()?.message else null
                val t = build()
                errors = listOfNotNull(cronError) + ScheduleMath.validate(t, System.currentTimeMillis())
                if (errors.isEmpty()) onSave(t)?.let { errors = listOf(it) }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
