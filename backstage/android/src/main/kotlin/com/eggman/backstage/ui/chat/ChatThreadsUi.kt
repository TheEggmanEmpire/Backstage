package com.eggman.backstage.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.data.ChatThread
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.GROUP_GAP
import com.eggman.backstage.ui.components.GroupHeading
import com.eggman.backstage.ui.components.MenuEntry
import com.eggman.backstage.ui.components.MoreButton
import com.eggman.backstage.ui.components.SearchField
import com.eggman.backstage.ui.components.segmentShape
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Pure texts of the chat history (unit-tested). */
object ChatThreadTexts {
    const val HISTORY = "Chat history"
    const val NEW_CHAT = "New chat"
    const val BACK = "Back to the chat"
    const val EMPTY = "No earlier chats yet. Every chat is kept here; \"New chat\" starts another one."

    /** "3 Nov 14:02 · DeX desktop · 2 messages · 7 steps" */
    fun subtitle(t: ChatThread, zone: ZoneId = ZoneId.systemDefault()): String = buildList {
        add(DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.getDefault()).withZone(zone).format(Instant.ofEpochMilli(t.lastActiveMs)))
        when (t.target?.lowercase()) {
            "desktop" -> add("DeX desktop")
            "phone" -> add("Phone")
            "hidden" -> add("Per-app screen")
        }
        add(if (t.messageCount == 1) "1 message" else "${t.messageCount} messages")
        if (t.steps > 0) add(if (t.steps == 1) "1 step" else "${t.steps} steps")
    }.joinToString(" · ")

    fun matches(t: ChatThread, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return t.displayTitle.contains(q, true) || t.entries.any { it.text.contains(q, true) }
    }
}

/**
 * The chat header's thread buttons: chat history, "New chat" and export (the in-app chat and the popup chat alike). In a
 * very narrow window, or with very large text, the last two are in a menu.
 */
@Composable
internal fun ThreadButtons(vm: AgentViewModel) {
    val showing by vm.showThreads.collectAsState()
    val context = LocalContext.current
    fun export() {
        val t = vm.threads.get(vm.threadId.value)
        if (t == null || t.isEmpty) Toast.makeText(context, "Nothing to export yet", Toast.LENGTH_SHORT).show()
        else ChatExport.share(context, ChatExport.fileName(t.displayTitle), ChatExport.markdown(t))
    }
    ActionButton(if (showing) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.History,
        if (showing) ChatThreadTexts.BACK else ChatThreadTexts.HISTORY, { vm.showThreads.value = !showing })
    if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < NARROW_HEADER) MoreButton("More for this chat", listOf(listOf(
        MenuEntry(ChatThreadTexts.NEW_CHAT, Icons.Rounded.AddComment, onClick = vm::newChat),
        MenuEntry("Export this chat", Icons.Rounded.Share, onClick = ::export),
    ))) else {
        ActionButton(Icons.Rounded.AddComment, ChatThreadTexts.NEW_CHAT, vm::newChat)
        ActionButton(Icons.Rounded.Share, "Export this chat", ::export)
    }
}

/** Window width in dp, divided by the font scale, below which the title needs the room of a button. */
private const val NARROW_HEADER = 260

/** The chat history: earlier threads, newest first; tap one to continue it, the menu renames or deletes it. */
@Composable
internal fun ThreadList(vm: AgentViewModel, modifier: Modifier = Modifier) {
    val threads by vm.threads.threads.collectAsState()
    val current by vm.threadId.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var renaming by remember { mutableStateOf<ChatThread?>(null) }
    val context = LocalContext.current
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        GroupHeading(ChatThreadTexts.HISTORY, action = if (threads.isEmpty()) null else {
            { TextButton(onClick = { ChatExport.share(context, "backstage-chats.md", ChatExport.markdownAll(threads)) }) { Text("Export all") } }
        })
        if (threads.size > 3) SearchField(query, { query = it }, "Search chats", Modifier.fillMaxWidth().padding(bottom = 8.dp))
        val shown = threads.filter { ChatThreadTexts.matches(it, query) }
        if (shown.isEmpty()) Text(ChatThreadTexts.EMPTY, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
            itemsIndexed(shown, key = { _, t -> t.id }) { i, t ->
                ThreadRow(t, current = t.id == current, shape = segmentShape(i, shown.size), onOpen = { vm.openThread(t.id) }, onRename = { renaming = t },
                    onDelete = { vm.deleteThread(t.id) },
                    onExport = { ChatExport.share(context, ChatExport.fileName(t.displayTitle), ChatExport.markdown(t)) })
            }
        }
    }
    renaming?.let { t ->
        var title by remember(t.id) { mutableStateOf(t.displayTitle) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename chat") },
            text = { BackstageTextField(title, { title = it.take(ChatThread.TITLE_CHARS * 2) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.renameThread(t.id, title); renaming = null }) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ThreadRow(t: ChatThread, current: Boolean, shape: Shape, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit, onExport: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onOpen, Modifier.fillMaxWidth().semantics { contentDescription = "Open chat: ${t.displayTitle}" }, shape = shape,
        color = if (current) colors.secondaryContainer else colors.surfaceContainerLow) {
        Row(Modifier.heightIn(min = 64.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(t.displayTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text((if (current) "Current chat · " else "") + ChatThreadTexts.subtitle(t), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            MoreButton("Chat options", listOf(
                listOf(MenuEntry("Rename", Icons.Outlined.Edit, onClick = onRename), MenuEntry("Export (Markdown)", Icons.Outlined.Share, onClick = onExport)),
                listOf(MenuEntry("Delete", Icons.Outlined.Delete, destructive = true, onClick = onDelete)),
            ))
        }
    }
}
