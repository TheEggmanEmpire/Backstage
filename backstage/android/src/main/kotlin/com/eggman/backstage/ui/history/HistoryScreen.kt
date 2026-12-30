package com.eggman.backstage.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.agent.api.TaskSnapshot
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.CONTENT_MAX_WIDTH
import com.eggman.backstage.ui.PageHeader
import com.eggman.backstage.ui.StatusText
import com.eggman.backstage.ui.chat.PlanCard
import com.eggman.backstage.ui.chat.SubAgentsCard
import com.eggman.backstage.ui.chat.sourceLabel
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.GROUP_GAP
import com.eggman.backstage.ui.components.StatusPill
import com.eggman.backstage.ui.components.segmentShape
import java.text.DateFormat
import java.util.Date

@Composable
fun HistoryScreen(vm: AgentViewModel, modifier: Modifier = Modifier, menu: (@Composable () -> Unit)? = null) {
    var items by remember { mutableStateOf<List<TaskSnapshot>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reload) { items = vm.history() }

    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        PageHeader("Task history", menu = menu) { ActionButton(Icons.Rounded.Refresh, "Refresh", { reload++ }) }
        val list = items
        when {
            list == null -> Text("Loading…", Modifier.padding(16.dp))
            list.isEmpty() -> Text("No tasks yet.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.widthIn(max = CONTENT_MAX_WIDTH), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
                itemsIndexed(list, key = { _, s -> s.id }) { i, s ->
                    HistoryRow(s, expanded == s.id, segmentShape(i, list.size), { expanded = if (expanded == s.id) null else s.id }) { vm.rerun(s) }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(s: TaskSnapshot, expanded: Boolean, shape: Shape, onToggle: () -> Unit, onRunAgain: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onToggle, Modifier.fillMaxWidth(), shape = shape, color = colors.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                val (container, tint) = when (s.status) {
                    TaskStatus.SUCCEEDED -> colors.secondaryContainer to colors.onSecondaryContainer
                    TaskStatus.FAILED -> colors.errorContainer to colors.onErrorContainer
                    else -> colors.surfaceContainerHighest to colors.onSurfaceVariant
                }
                StatusPill(statusLabel(s.status), container = container, tint = tint)
                Text(listOf(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.startedAtMs)), sourceLabel(s.request.source),
                    s.request.target.name.lowercase(), StatusText.elapsed(s, System.currentTimeMillis())).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Text(s.request.prompt, style = MaterialTheme.typography.bodyLarge, maxLines = if (expanded) 20 else 2, overflow = TextOverflow.Ellipsis)
            s.result?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = if (expanded) 40 else 2, overflow = TextOverflow.Ellipsis)
            }
            if (expanded) {
                val cards = Modifier.heightIn(max = 320.dp)
                if (s.plan.isNotEmpty()) PlanCard(s.plan, cards, colors.surfaceContainerHigh)
                if (s.subAgents.isNotEmpty()) SubAgentsCard(s.subAgents, cards, colors.surfaceContainerHigh)
                Text("${s.step} steps", style = MaterialTheme.typography.bodySmall)
                // Measured on this phone and never sent anywhere.
                s.timing?.summary()?.takeIf { it.isNotEmpty() }?.let { Text("Time: $it", style = MaterialTheme.typography.bodySmall) }
                FilledTonalButton(onClick = onRunAgain) { Text("Run again…") }
            }
        }
    }
}

private fun statusLabel(s: TaskStatus) = when (s) {
    TaskStatus.QUEUED -> "Queued"
    TaskStatus.RUNNING -> "Running"
    TaskStatus.WAITING_FOR_USER -> "Waiting"
    TaskStatus.SUCCEEDED -> "Done"
    TaskStatus.FAILED -> "Failed"
    TaskStatus.CANCELLED -> "Stopped"
}
