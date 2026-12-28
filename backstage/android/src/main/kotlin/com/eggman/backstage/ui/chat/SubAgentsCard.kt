package com.eggman.backstage.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eggman.backstage.agent.api.SubAgentStatus
import com.eggman.backstage.agent.api.SubAgentView
import com.eggman.backstage.ui.BackstageCard

@Composable
fun SubAgentsCard(subAgents: List<SubAgentView>, modifier: Modifier = Modifier) {
    var expandedIds by remember { mutableStateOf(emptySet<String>()) }
    val scrollable = subAgents.size > 3 || subAgents.any { it.id in expandedIds || (it.screenOwner != null && !it.status.finished) }
    val rowsModifier = if (scrollable) Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()) else Modifier

    BackstageCard(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(SubAgentText.headline(subAgents), style = MaterialTheme.typography.labelLarge)
            Column(rowsModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                subAgents.forEach { view ->
                    key(view.id) {
                        val expanded = view.id in expandedIds
                        SubAgentRow(view, expanded) {
                            expandedIds = if (expanded) expandedIds - view.id else expandedIds + view.id
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubAgentRow(view: SubAgentView, expanded: Boolean, onToggle: () -> Unit) {
    val color = Color(view.color)
    val colors = MaterialTheme.colorScheme
    val status = SubAgentText.statusLabel(view.status, view.screen)
    val detail = SubAgentText.detailLine(view)
    val statusColor = when (view.status) {
        SubAgentStatus.FAILED, SubAgentStatus.ASKING -> colors.error
        SubAgentStatus.STOPPED -> colors.outline
        SubAgentStatus.SUCCEEDED -> colors.primary
        SubAgentStatus.RUNNING, SubAgentStatus.WAITING -> colors.tertiary
    }

    Column {
        Column(Modifier.fillMaxWidth()
            .clickable(onClickLabel = if (expanded) "Collapse details" else "Expand details", onClick = onToggle)
            .clearAndSetSemantics { contentDescription = "${view.name}, $status, $detail" }
            .padding(vertical = 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(color, CircleShape))
                Text(view.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (view.screen) Icon(Icons.Default.Smartphone, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                if (view.status == SubAgentStatus.RUNNING) {
                    CircularProgressIndicator(Modifier.size(12.dp), color = color, strokeWidth = 1.5.dp)
                }
                Text(status, style = MaterialTheme.typography.labelSmall, color = statusColor)
            }
            Text(detail, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        view.model?.let { Text(it, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.labelSmall) }
        view.screenOwner?.takeUnless { view.status.finished }?.let { owner ->
            val context = androidx.compose.ui.platform.LocalContext.current
            Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { com.eggman.backstage.ui.hidden.HiddenScreenView(it, owner) },
                    modifier = Modifier.width(72.dp).height(144.dp),
                )
                androidx.compose.material3.TextButton(onClick = {
                    com.eggman.backstage.ui.hidden.HiddenScreenPopups.show(context, owner)
                }) { Text("Pop out") }
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = 16.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Task: ${view.task}", style = MaterialTheme.typography.bodySmall)
                if (view.log.isNotEmpty()) {
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.width(2.dp).fillMaxHeight().background(color))
                        Text(view.log.mapIndexed { index, line -> "${index + 1}. $line" }.joinToString("\n"),
                            fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
