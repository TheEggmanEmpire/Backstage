package com.eggman.backstage.ui.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.automation.QuickAction
import com.eggman.backstage.automation.QuickActionStore
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.Widgets
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.Emphasis
import com.eggman.backstage.ui.components.GroupHeading
import com.eggman.backstage.ui.components.ListRow
import com.eggman.backstage.ui.components.MenuEntry
import com.eggman.backstage.ui.components.MoreButton
import com.eggman.backstage.ui.components.SegmentedGroup
import com.eggman.backstage.ui.settings.targetLabel

/** Saved one-tap tasks: create, edit, reorder, delete and run. */
@Composable
fun QuickActionsSection(onRun: (String) -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { QuickActionStore.get(context) }
    var version by remember { mutableIntStateOf(0) }
    val actions = remember(version) { store.list() }
    var editing by remember { mutableStateOf<QuickAction?>(null) }
    val changed = { version++; Widgets.updateQuick(context) }

    GroupHeading("Quick actions", action = { NewButton { editing = QuickAction("", "", "") } })
    SegmentedGroup {
        if (actions.isEmpty()) Text("Save tasks you repeat often and run them with one tap — here, from the bubble or from a home-screen widget.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        actions.forEachIndexed { i, a ->
            ListRow(a.name, detail = a.prompt, detailLines = 2, onClick = { editing = a }, onClickLabel = "Edit") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionButton(Icons.Rounded.PlayArrow, "Run ${a.name}", {
                        AgentAccess.submit(TaskRequest(a.prompt, Source.CHAT, target = a.target, waiverText = a.prompt))
                        onRun(a.name)
                    }, emphasis = Emphasis.TONAL)
                    MoreButton("More for ${a.name}", listOf(
                        listOfNotNull(
                            MenuEntry("Edit", Icons.Outlined.Edit) { editing = a },
                            MenuEntry("Move up", Icons.Rounded.ArrowUpward) { store.move(a.id, -1); changed() }.takeIf { i > 0 },
                            MenuEntry("Move down", Icons.Rounded.ArrowDownward) { store.move(a.id, 1); changed() }.takeIf { i < actions.lastIndex },
                        ),
                        listOf(MenuEntry("Delete", Icons.Outlined.Delete, destructive = true) { store.delete(a.id); changed() }),
                    ))
                }
            }
        }
    }
    editing?.let { a ->
        var name by remember(a) { mutableStateOf(a.name) }
        var prompt by remember(a) { mutableStateOf(a.prompt) }
        var target by remember(a) { mutableStateOf(a.target) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (a.id.isEmpty()) "New quick action" else "Edit quick action") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BackstageTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                    BackstageTextField(prompt, { prompt = it }, Modifier.fillMaxWidth(), label = { Text("Task") }, minLines = 2)
                    ChoiceGroup(Target.entries.map { it to targetLabel(it) }, target, { target = it })
                    if (a.id.isNotEmpty()) TextButton(onClick = { store.delete(a.id); editing = null; changed() }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = prompt.isNotBlank(), onClick = {
                    store.upsert(a.copy(name = name, prompt = prompt, target = target))
                    editing = null
                    changed()
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

/** Adds an entry to the group whose heading it stands in. */
@Composable
internal fun NewButton(onClick: () -> Unit) = FilledTonalButton(onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
    Icon(Icons.Rounded.Add, null, Modifier.size(ButtonDefaults.IconSize))
    Text("New", Modifier.padding(start = ButtonDefaults.IconSpacing))
}
