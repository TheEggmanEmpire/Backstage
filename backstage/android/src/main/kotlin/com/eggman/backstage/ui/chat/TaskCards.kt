package com.eggman.backstage.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.eggman.backstage.agent.api.Answers
import com.eggman.backstage.agent.api.PlanStep
import com.eggman.backstage.ui.BackstageCard
import com.eggman.backstage.ui.components.BusyMark
import com.eggman.backstage.ui.components.IconBadge

/** What the agent waits for: an approval with its two answers, or a question with its choices. */
@Composable
internal fun QuestionBar(text: String, confirm: Boolean, choices: List<String>, onAnswer: (String) -> Unit, modifier: Modifier = Modifier, maxTextHeight: Dp = 240.dp) {
    val colors = MaterialTheme.colorScheme
    BackstageCard(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), containerColor = colors.tertiaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBadge(if (confirm) Icons.Rounded.Shield else Icons.AutoMirrored.Rounded.HelpOutline, container = colors.tertiary, tint = colors.onTertiary)
                Text(if (confirm) "Approve this action?" else "The agent asks", style = MaterialTheme.typography.titleMedium)
            }
            key(text) {
                Text(text, modifier = Modifier.fillMaxWidth().heightIn(max = maxTextHeight).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (confirm) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onAnswer(Answers.DENY) }, Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(12.dp, 8.dp)) { Text("Deny") }
                Button(onClick = { onAnswer(Answers.APPROVE) }, Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(12.dp, 8.dp)) { Text("Approve") }
            } else if (choices.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.take(4).forEach { c -> FilledTonalButton(onClick = { onAnswer(c) }) { Text(c) } }
            }
        }
    }
}

@Composable
fun PlanCard(plan: List<PlanStep>, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainerLow) {
    BackstageCard(modifier.fillMaxWidth(), containerColor = color) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Plan  ${plan.count { it.status == "done" }}/${plan.size}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            plan.forEach { step ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val mark = Modifier.size(20.dp)
                    when (step.status) {
                        "done" -> Icon(Icons.Rounded.CheckCircle, step.status, mark, tint = MaterialTheme.colorScheme.primary)
                        "in_progress" -> BusyMark(Modifier.semantics { contentDescription = step.status }, 20.dp)
                        "skipped" -> Icon(Icons.Rounded.RemoveCircleOutline, step.status, mark, tint = MaterialTheme.colorScheme.outline)
                        else -> Icon(Icons.Rounded.RadioButtonUnchecked, step.status, mark, tint = MaterialTheme.colorScheme.outline)
                    }
                    Text(step.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        color = if (step.status == "in_progress") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
