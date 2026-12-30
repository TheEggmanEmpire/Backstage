package com.eggman.backstage.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.omp.engine.OmpEventMapper
import com.eggman.backstage.ui.report.ReportableAiResponse

/**
 * The conversation, shared by the in-app chat and the popup chat. Steps that follow each other are one list. A question that
 * still waits ([pending]) stands in its own card with the answers, so it is left out here until it is answered.
 */
internal fun LazyListScope.transcriptItems(entries: List<Transcript.Entry>, pending: String? = null) = itemsIndexed(entries, key = { _, e -> e.id }) { i, entry ->
    if (pending != null && i == entries.lastIndex && entry.kind == Transcript.Kind.QUESTION && entry.text == pending) return@itemsIndexed
    val step = entry.kind == Transcript.Kind.ACTION
    val first = !step || entries.getOrNull(i - 1)?.kind != Transcript.Kind.ACTION
    val last = !step || entries.getOrNull(i + 1)?.kind != Transcript.Kind.ACTION
    Box(Modifier.padding(top = if (first) 12.dp else 2.dp)) { EntryRow(entry, first, last) }
}

/** The user's words sit at the end, the agent's at the start; the corner next to the speaker is small. */
private val USER_BUBBLE = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp)
private val AGENT_BUBBLE = RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 20.dp)

/** One line of the conversation. [first] and [last]: where a step stands in its run of steps. */
@Composable
internal fun EntryRow(e: Transcript.Entry, first: Boolean = true, last: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    when (e.kind) {
        Transcript.Kind.USER, Transcript.Kind.ANSWER -> Column(Modifier.fillMaxWidth().padding(start = 40.dp), horizontalAlignment = Alignment.End) {
            if (e.source != null && e.source != Source.CHAT) Text(sourceLabel(e.source), Modifier.padding(end = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            Bubble(e.text, USER_BUBBLE, colors.primaryContainer)
            CopyButton(e.text)
        }
        Transcript.Kind.RESULT -> Column(Modifier.fillMaxWidth().padding(end = 16.dp)) {
            e.thinking?.let { ThinkingBlock(e.id, it, e.thinkingActive) }
            if (e.text.isNotEmpty()) {
                ReportableAiResponse(e.text, e.taskId) { report -> Bubble(e.text, AGENT_BUBBLE, colors.surfaceContainerHigh, report) }
                CopyButton(e.text)
            }
        }
        Transcript.Kind.QUESTION -> Column(Modifier.fillMaxWidth().padding(end = 16.dp)) {
            ReportableAiResponse(e.text, e.taskId) { report -> Bubble(e.text, AGENT_BUBBLE, colors.tertiaryContainer, report) }
            CopyButton(e.text)
        }
        Transcript.Kind.ACTION -> StepRow(e, first, last)
        Transcript.Kind.ERROR -> Surface(Modifier.fillMaxWidth(), RoundedCornerShape(20.dp), colors.errorContainer) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(20.dp))
                Text(e.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Transcript.Kind.INFO -> Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Info, null, Modifier.size(16.dp), tint = colors.outline)
            Text(e.text, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun Bubble(text: String, shape: Shape, color: Color, modifier: Modifier = Modifier) =
    Surface(shape = shape, color = color) { Text(text, modifier.widthIn(max = 560.dp).padding(horizontal = 16.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyLarge) }

/** A step of the agent: what it did, and its output behind a tap. */
@Composable
private fun StepRow(e: Transcript.Entry, first: Boolean, last: Boolean) {
    var expanded by remember(e.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val top = if (first) 16.dp else 4.dp
    val bottom = if (last) 16.dp else 4.dp
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom), colors.surfaceContainerLow) {
        Column(Modifier.then(if (e.detail.isEmpty()) Modifier
            else Modifier.clickable(role = Role.Button, onClickLabel = if (expanded) "Hide output" else "Show output") { expanded = !expanded })) {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.TouchApp, null, Modifier.size(18.dp), tint = colors.primary)
                Text((if (e.step > 0) "${e.step}. " else "") + e.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = if (expanded) 12 else if (e.singleLine || e.detail.isNotEmpty()) 1 else 3, overflow = TextOverflow.Ellipsis)
                if (e.detail.isNotEmpty()) Chevron(expanded)
            }
            if (expanded && e.detail.isNotEmpty()) Text(e.detail, Modifier.padding(start = 46.dp, end = 16.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun Chevron(expanded: Boolean) {
    val turn by animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
    Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Small copy icon under a message. */
@Composable
private fun CopyButton(text: String) {
    val context = LocalContext.current
    IconButton(onClick = { ChatExport.copy(context, text) }, modifier = Modifier.size(36.dp)) {
        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy message", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shared by the in-app chat and popup/bubble sheets. Only provider-visible reasoning is displayed. */
@Composable
internal fun ThinkingBlock(id: Long, text: String, active: Boolean) {
    var expanded by remember(id, active) { mutableStateOf(active) }
    val hidden = text == OmpEventMapper.HIDDEN_THINKING
    Column(Modifier.widthIn(max = 560.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (hidden) text else "Thinking", Modifier.padding(end = 4.dp))
            Chevron(expanded)
        }
        if (expanded && !hidden && text.isNotEmpty()) Text(text,
            Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun sourceLabel(s: Source): String = when (s) {
    Source.CHAT -> "Chat"
    Source.VOICE -> "Voice"
    Source.WAKE_WORD -> "Wake word"
    Source.OVERLAY -> "Bubble"
    Source.TILE -> "Quick tile"
    Source.ASSIST -> "Assistant"
    Source.SHARE -> "Shared"
    Source.TASKER -> "Tasker / plugin"
    Source.BROADCAST -> "Broadcast"
    Source.SCHEDULE -> "Schedule"
    Source.MCP -> "MCP client"
    Source.NOTIFICATION -> "Notification"
    Source.WIDGET -> "Widget"
    Source.POPUP_CHAT -> "Popup chat"
    Source.RULE -> "Notification rule"
    Source.EVENT -> "Device event"
}
