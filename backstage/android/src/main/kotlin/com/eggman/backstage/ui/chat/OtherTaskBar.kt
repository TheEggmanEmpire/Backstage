package com.eggman.backstage.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.TaskStatus
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.BackstageCard
import com.eggman.backstage.ui.StatusText
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.Emphasis

/** While the agent works for another chat: what it does there, with the ways to open that chat and to stop the task. */
@Composable
internal fun OtherTaskBar(vm: AgentViewModel, state: AgentState, modifier: Modifier = Modifier) {
    val thread by vm.threadId.collectAsState()
    val task = ChatTasks.elsewhere(state, thread) ?: return
    val asks = task.status == TaskStatus.WAITING_FOR_USER
    val colors = MaterialTheme.colorScheme
    BackstageCard(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), containerColor = if (asks) colors.tertiaryContainer else colors.surfaceContainerHigh) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Another chat: ${task.request.prompt.trim()}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(StatusText.line(state), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ActionButton(Icons.AutoMirrored.Rounded.OpenInNew, "Open the chat of this task", { ChatTasks.thread(task)?.let(vm::openThread) })
            ActionButton(Icons.Rounded.Stop, "Stop the task of the other chat", { vm.stopTask(task.id) }, emphasis = Emphasis.DANGER)
        }
    }
}
