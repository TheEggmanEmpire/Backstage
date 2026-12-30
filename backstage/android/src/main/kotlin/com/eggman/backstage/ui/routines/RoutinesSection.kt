package com.eggman.backstage.ui.routines

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.BuildConfig
import com.eggman.backstage.agent.api.Agents
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.routines.Routine
import com.eggman.backstage.routines.RoutineLaunch
import com.eggman.backstage.routines.RoutinePlayer
import com.eggman.backstage.routines.RoutineResult
import com.eggman.backstage.routines.RoutineRunRequest
import com.eggman.backstage.routines.RoutineTools
import com.eggman.backstage.routines.RoutineValues
import com.eggman.backstage.ui.Section
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.Emphasis
import com.eggman.backstage.ui.components.ListRow
import com.eggman.backstage.ui.components.MenuEntry
import com.eggman.backstage.ui.components.MoreButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private enum class Dialog { STEPS, EDIT, DELETE, RUN }

internal object RoutineUi {
    data class Run(val routine: Routine, val launch: RoutineLaunch)
    val latest = MutableStateFlow<Run?>(null)

    fun start(routine: Routine, values: Map<String, String>): String? {
        return try {
            RoutineValues.fill(routine, values)
            val submit = RoutineTools.submitFromUi ?: return "Routine replay is unavailable."
            latest.value = Run(routine, submit(RoutineRunRequest(routine.id, values.toMap())))
            null
        } catch (failure: Exception) {
            failure.message ?: "Could not start the routine."
        }
    }
}

@Composable
fun RoutinesSection() {
    val context = LocalContext.current
    val store = remember(context) { RoutineTools.store(context) }
    val scope = rememberCoroutineScope()
    val version by store.revision.collectAsState()
    var selected by remember { mutableStateOf<Pair<Routine, Dialog>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val routines = remember(version) { store.list() }
    Section("Routines") {
        if (routines.isEmpty()) Text("Ask the agent to save a task’s device steps as a routine.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        RoutineRunStatus()
        message?.let { Text(it) }
        routines.forEach { routine ->
            val blocked = RoutinePlayer.blockedTarget(routine.target, BuildConfig.PLAY_DISTRIBUTION)
            ListRow(routine.name, detail = "${routine.target.label} · ${routine.steps.size} steps", problem = blocked, onClickLabel = "Steps",
                onClick = { selected = routine to Dialog.STEPS }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionButton(Icons.Rounded.PlayArrow, "Run ${routine.name}", { selected = routine to Dialog.RUN }, emphasis = Emphasis.TONAL, enabled = blocked == null)
                    MoreButton("More for ${routine.name}", listOf(
                        listOf(
                            MenuEntry("Steps", Icons.Outlined.FormatListNumbered) { selected = routine to Dialog.STEPS },
                            MenuEntry("Edit", Icons.Outlined.Edit) { selected = routine to Dialog.EDIT },
                            MenuEntry("Pin", Icons.Outlined.PushPin, enabled = blocked == null) { message = RoutineShortcuts.pin(context, routine) },
                        ),
                        listOf(MenuEntry("Delete", Icons.Outlined.Delete, destructive = true) { selected = routine to Dialog.DELETE }),
                    ))
                }
            }
        }
    }
    val (routine, dialog) = selected ?: return
    val dismiss = { selected = null }
    when (dialog) {
        Dialog.STEPS -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(routine.name) },
            text = { StepList(routine) },
            confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
        )
        Dialog.EDIT -> EditRoutine(routine, dismiss) { name, blanks, error ->
            scope.launch {
                try {
                    store.edit(routine.id, name.trim(), blanks)
                    dismiss()
                } catch (c: CancellationException) {
                    throw c
                } catch (failure: Exception) {
                    error(failure.message ?: "Could not save the changes.")
                }
            }
        }
        Dialog.DELETE -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Delete ${routine.name}?") },
            confirmButton = { TextButton(onClick = {
                scope.launch {
                    try {
                        if (store.delete(routine.id)) RoutineShortcuts.disable(context, routine.id)
                        dismiss()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (failure: Exception) {
                        message = failure.message ?: "Could not delete the routine."
                        dismiss()
                    }
                }
            }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        )
        Dialog.RUN -> RunRoutineDialog(routine, dismiss, dismiss)
    }
}

@Composable
internal fun StepList(routine: Routine) {
    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        routine.steps.forEachIndexed { i, step -> Text("${i + 1}. ${step.description(revealValues = true)}") }
    }
}

@Composable
private fun EditRoutine(
    routine: Routine, dismiss: () -> Unit,
    save: (String, List<com.eggman.backstage.routines.RoutineBlank>, (String) -> Unit) -> Unit,
) {
    var name by remember(routine.id) { mutableStateOf(routine.name) }
    var blanks by remember(routine.id) { mutableStateOf(routine.blanks) }
    var error by remember(routine.id) { mutableStateOf<String?>(null) }
    var busy by remember(routine.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Edit routine") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackstageTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                blanks.forEachIndexed { i, blank ->
                    BackstageTextField(blank.default, { value ->
                        blanks = blanks.toMutableList().apply { this[i] = blank.copy(default = value) }
                    }, label = { Text("{${blank.name}} default") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(blank.selectsItem, { value ->
                            blanks = blanks.toMutableList().apply { this[i] = blank.copy(selectsItem = value) }
                        })
                        Text("Selects an item")
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !busy && name.isNotBlank(), onClick = {
            error = null
            busy = true
            save(name, blanks) { message -> error = message; busy = false }
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } },
    )
}

@Composable
internal fun RunRoutineDialog(routine: Routine, dismiss: () -> Unit, onStarted: () -> Unit) {
    var values by remember(routine.id) { mutableStateOf(routine.blanks.associate { it.name to it.default }) }
    var error by remember(routine.id) { mutableStateOf<String?>(null) }
    val blocked = RoutinePlayer.blockedTarget(routine.target, BuildConfig.PLAY_DISTRIBUTION)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Run ${routine.name}?") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${routine.target.label} · ${routine.steps.size} steps")
                blocked?.let { Text(it) }
                routine.blanks.forEach { blank ->
                    BackstageTextField(values[blank.name].orEmpty(), { values = values + (blank.name to it) },
                        label = { Text(blank.name) }, modifier = Modifier.fillMaxWidth())
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = blocked == null, onClick = {
                error = RoutineUi.start(routine, values)
                if (error == null) onStarted()
            }) { Text("Run") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun RoutineRunStatus(onlyId: String? = null, onHandoff: () -> Unit = {}) {
    val latest by RoutineUi.latest.collectAsState()
    val run = latest?.takeIf { onlyId == null || it.routine.id == onlyId } ?: return
    var finished by remember(run.launch.task.id) { mutableStateOf<String?>(null) }
    var stopped by remember(run.launch.task.id) { mutableStateOf<RoutineResult.Stopped?>(null) }
    LaunchedEffect(run.launch.task.id) {
        val snapshot = run.launch.task.await()
        finished = snapshot.result
        stopped = if (run.launch.result.isCompleted) run.launch.result.await() as? RoutineResult.Stopped else null
    }
    val end = finished
    if (end == null) {
        Text("Running ${run.routine.name}…")
        TextButton(onClick = { Agents.controller.cancel(run.launch.task.id) }) { Text("Stop") }
        return
    }
    Text(end)
    stopped?.takeUnless { it.declined }?.agentPrompt?.let { prompt ->
        TextButton(onClick = {
            Agents.controller.submit(TaskRequest(prompt, Source.CHAT, Target.valueOf(run.routine.target.name),
                attachments = mapOf("conversation" to "new")))
            RoutineUi.latest.compareAndSet(run, null)
            onHandoff()
        }) { Text("Let the agent finish") }
    }
}
