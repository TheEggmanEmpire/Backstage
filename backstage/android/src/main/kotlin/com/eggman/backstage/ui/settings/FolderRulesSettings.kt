package com.eggman.backstage.ui.settings

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.eggman.backstage.data.FolderRule
import com.eggman.backstage.data.Settings
import com.eggman.backstage.linux.FolderPaths
import com.eggman.backstage.linux.FolderTrashCan
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the folder settings decide, without a screen. */
internal object FolderRulesLogic {
    const val MAX_FOLDERS = 10
    val suggestions = listOf("DCIM", "Documents", "Download", "Pictures")
    private const val MAX_PATH = 300

    /** Folders added since [before] start with “No deleting”, unless their path has a rule already. */
    fun protectNew(before: Collection<String>, now: List<LinuxHost.Folder>, rules: Map<String, FolderRule>): Map<String, FolderRule> =
        rules + now.filter { it.name !in before && it.path !in rules }.associate { it.path to FolderRule.KEEP }

    /** The path as Linux sees it for what the user typed: a full path or one inside the shared storage. Null: not a folder there. */
    fun storagePath(typed: String): String? {
        val text = typed.trim()
        if (text.isEmpty() || text.length > MAX_PATH || text.any { it.isISOControl() } || ".." in text.split('/')) return null
        val path = FolderPaths.canonical(if (text.startsWith("/")) text else "${FolderPaths.STORAGE}/$text")
        val volume = path.removePrefix("/media/storage/")
        if (volume == path || volume.isEmpty() || volume == "emulated" || volume == "self" || FolderPaths.inTrash(path)) return null
        return path
    }

    fun storageRules(rules: Map<String, FolderRule>): List<Pair<String, FolderRule>> =
        rules.filterKeys { !FolderPaths.picked(it) }.toList().sortedBy { it.first.lowercase() }

    /** The path the way Android's file apps show it. */
    fun shown(path: String): String = when {
        path == FolderPaths.STORAGE -> "Whole shared storage"
        path.startsWith("${FolderPaths.STORAGE}/") -> path.removePrefix("${FolderPaths.STORAGE}/")
        else -> path
    }
}

/** The phone folders Linux works in, with a rule for each, and the Trash. */
@Composable
internal fun FolderRulesSection(store: BackstageSettingsStore) {
    val settings = store.core ?: return
    val host = LinuxHosts.current ?: return
    FolderSettings(settings, host)
    TrashSettings(settings)
}

@Composable
private fun FolderSettings(settings: Settings, host: LinuxHost) {
    var rules by remember { mutableStateOf(settings.folderRules) }
    var refresh by remember { mutableIntStateOf(0) }
    var containers by remember { mutableStateOf<List<LinuxHost.Container>?>(null) }
    var folders by remember { mutableStateOf<Map<String, List<LinuxHost.Folder>>>(emptyMap()) }
    /** Containers that see the whole shared storage; those do not see added folders. */
    var direct by remember { mutableStateOf<Set<String>>(emptySet()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Pair<LinuxHost.Container, LinuxHost.Folder>?>(null) }
    // Android may end the app while its folder picker is open; the folder that comes back still gets its rule.
    var pickingFor by rememberSaveable { mutableStateOf<String?>(null) }
    var pickingBefore by rememberSaveable { mutableStateOf(arrayListOf<String>()) }

    fun save(next: Map<String, FolderRule>) { settings.folderRules = next; rules = next }

    LifecycleResumeEffect(Unit) {
        pickingFor?.let { id ->
            runCatching { host.folders(id) }.onSuccess { now ->
                save(FolderRulesLogic.protectNew(pickingBefore, now, settings.folderRules))
                pickingFor = null
            }
        }
        refresh++
        onPauseOrDispose { }
    }
    LaunchedEffect(refresh) {
        try {
            val found = host.containers().filter { it.installed }
            val (read, storage) = withContext(Dispatchers.IO) {
                found.associate { it.id to host.folders(it.id) } to found.map { it.id }.filter { host.storagePath(it) != null }.toSet()
            }
            containers = found; folders = read; direct = storage; problem = null
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            problem = e.message ?: "Linux is not available."
        }
    }

    SettingsSection("Folders and rules", "Phone folders that Linux can use, and what may happen in them. “No deleting” keeps every file: " +
        "programs can add and change files, but what they delete, empty or replace goes to the Trash. “Read only” refuses every change.") {
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val all = containers
        when {
            all == null -> if (problem == null) Text("Asking Linux…", style = MaterialTheme.typography.bodySmall)
            all.isEmpty() -> Text("No Linux is installed yet. Install one on the Linux page.", style = MaterialTheme.typography.bodySmall)
            host.privileged -> if (direct.isEmpty()) Text("Linux has no access to the shared storage. It can be turned on for each Linux on the Linux page.", style = MaterialTheme.typography.bodySmall)
            else -> {
                Text("In folders you add here, the rule holds for every Linux program. Linux sees them in ${FolderPaths.PICKED}. " +
                    "One limit of “No deleting”: when a program changes parts of a file without emptying it first, as databases do, the earlier content is kept " +
                    "only for files up to 32 MB, and not while the Trash is off or full. Text added at the end of a file makes no copy.", style = MaterialTheme.typography.bodySmall)
                all.forEach { container ->
                    key(container.id) {
                        val own = folders[container.id].orEmpty()
                        Text(if (all.size == 1) "Added folders" else "Added folders of ${container.name}", style = MaterialTheme.typography.labelLarge)
                        if (container.id in direct) Text("This Linux sees the whole shared storage. Added folders count only while that is off.", style = MaterialTheme.typography.bodySmall)
                        else if (own.isEmpty()) Text("No folders yet.", style = MaterialTheme.typography.bodySmall)
                        own.forEach { folder ->
                            FolderRow(folder.name, if (folder.granted) null else "Android withdrew the access. Remove the folder and add it again.",
                                rules[folder.path] ?: FolderRule.FULL, { save(rules + (folder.path to it)) }, { removing = container to folder })
                        }
                        if (own.size < FolderRulesLogic.MAX_FOLDERS) FilledTonalButton(onClick = {
                            pickingBefore = ArrayList(own.map { it.name })
                            pickingFor = container.id
                            runCatching { host.pickFolder(container.id) }.onFailure { problem = "Android's folder picker did not open."; pickingFor = null }
                        }) { Text("Add a folder") }
                        else Text("${FolderRulesLogic.MAX_FOLDERS} folders is the most one Linux can have here.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (all.size > 1) Text("Folders with the same name share one rule.", style = MaterialTheme.typography.bodySmall)
            }
        }
        val byPath = FolderRulesLogic.storageRules(rules)
        if (direct.isNotEmpty() || byPath.isNotEmpty()) {
            StorageRules(byPath, { path, rule -> save(if (rule == null) rules - path else rules + (path to rule)) })
        }
    }
    removing?.let { (container, folder) ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${folder.name}?") },
            text = { Text("Linux loses its access to this folder. The files stay on the phone.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    runCatching { host.removeFolder(container.id, folder.name) }
                        .onSuccess { if (folders.none { (id, list) -> id != container.id && list.any { it.path == folder.path } }) save(rules - folder.path) }
                        .onFailure { problem = "The folder could not be removed." }
                    refresh++
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StorageRules(rules: List<Pair<String, FolderRule>>, onChange: (String, FolderRule?) -> Unit) {
    var typed by remember { mutableStateOf("") }
    Text("Shared storage", style = MaterialTheme.typography.labelLarge)
    Text("Linux reaches the phone's shared storage directly. Here the rules hold for the agent's file tools and for the usual commands it runs " +
        "(rm, mv, cp, find and similar). They prevent mistakes: other programs, such as Python scripts, output sent into a file with “>”, and your own terminal can still change and delete these files.",
        style = MaterialTheme.typography.bodySmall)
    rules.forEach { (path, rule) ->
        key(path) { FolderRow(FolderRulesLogic.shown(path), null, rule, { onChange(path, it) }, { onChange(path, null) }) }
    }
    fun known(path: String) = rules.any { it.first.equals(path, ignoreCase = true) }
    val offered = FolderRulesLogic.suggestions.filterNot { known("${FolderPaths.STORAGE}/$it") }
    if (offered.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        offered.forEach { name -> FilledTonalButton(onClick = { onChange("${FolderPaths.STORAGE}/$name", FolderRule.KEEP) }) { Text("Protect $name") } }
    }
    val path = FolderRulesLogic.storagePath(typed)
    BackstageTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text("Other folder") }, singleLine = true,
        placeholder = { Text("Music/Recordings") }, isError = typed.isNotBlank() && path == null,
        supportingText = { Text(if (typed.isNotBlank() && path == null) "This is not a folder on the shared storage or an SD card" else "A folder on the shared storage, or a full path") })
    FilledTonalButton(enabled = path != null && !known(path), onClick = { path?.let { onChange(it, FolderRule.KEEP) }; typed = "" }) { Text("Protect this folder") }
}

@Composable
private fun FolderRow(name: String, note: String?, rule: FolderRule, onRule: (FolderRule) -> Unit, onRemove: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        ChoiceGroup(FolderRule.entries.map { it to it.label }, rule, onRule)
        TextButton(onClick = onRemove) { Text("Remove") }
    }
}

@Composable
private fun TrashSettings(settings: Settings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val can = remember { FolderTrashCan.of(context, settings) }
    var on by remember { mutableStateOf(settings.folderTrash) }
    var open by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var limit by remember { mutableIntStateOf(SHOWN_FILES) }
    var listing by remember { mutableStateOf<FolderTrashCan.Listing?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<FolderTrashCan.Item?>(null) }
    var emptying by remember { mutableStateOf(false) }

    LaunchedEffect(open, refresh, limit) {
        if (open) listing = try { can.list(limit = limit) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { FolderTrashCan.Listing(emptyList(), "The Trash cannot be read: ${e.message}") }
    }
    fun work(action: suspend () -> String) {
        busy = true
        scope.launch {
            message = try { action() }
                catch (c: CancellationException) { throw c }
                catch (e: Exception) { "Failed: ${e.message ?: e.javaClass.simpleName}" }
                finally { busy = false }
            refresh++
        }
    }
    SettingsSection("Trash", "Files deleted or replaced in folders with “No deleting” stay here for 30 days.") {
        ToggleRow("Keep deleted files in the Trash", "Off: deleting, emptying and replacing files in those folders fails instead. Changes inside a file are still possible.", on) { on = it; settings.folderTrash = it }
        Text("Files from added folders are kept inside the app, up to 2 GB or a tenth of the free space; when that is full, deleting fails. " +
            "Files from shared storage stay on it, in the hidden folder ${FolderPaths.TRASH}.", style = MaterialTheme.typography.bodySmall)
        if (!open) FilledTonalButton(onClick = { open = true }) { Text("Show deleted files") }
        else {
            val shown = listing
            shown?.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (shown == null) Text("Reading the Trash…", style = MaterialTheme.typography.bodySmall)
            else if (shown.items.isEmpty()) Text("The Trash is empty.", style = MaterialTheme.typography.bodySmall)
            shown?.items?.forEach { item ->
                key(item.volume, item.id) {
                    Column {
                        Text(FolderRulesLogic.shown(item.path), style = MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(Formatter.formatShortFileSize(context, item.size),
                            DateUtils.getRelativeTimeSpanString(item.timeMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                            if (item.directory) "folder" else null, if (item.overwritten) "earlier content" else null).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !busy, onClick = { work { "Restored to ${FolderRulesLogic.shown(can.restore(item))}" } }) { Text("Restore") }
                            TextButton(enabled = !busy, onClick = { deleting = item }) { Text("Delete") }
                        }
                    }
                }
            }
            if (shown?.more == true) TextButton(onClick = { limit += SHOWN_FILES }) { Text("Show older files") }
            if (!shown?.items.isNullOrEmpty()) FilledTonalButton(enabled = !busy, onClick = { emptying = true }) { Text("Empty the Trash") }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    deleting?.let { item ->
        ConfirmDelete("Delete for good?", "${FolderRulesLogic.shown(item.path)} cannot be restored afterwards.", "Delete", { deleting = null }) {
            work { can.delete(item); "Deleted." }
        }
    }
    if (emptying) ConfirmDelete("Empty the Trash?", "All files in it are deleted for good.", "Empty", { emptying = false }) {
        work { can.empty(); "The Trash is empty." }
    }
}

@Composable
private fun ConfirmDelete(title: String, text: String, action: String, onClose: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = { onClose(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
)

/** How many files of the Trash are shown at first, and added with each “Show older files”. */
private const val SHOWN_FILES = 100
