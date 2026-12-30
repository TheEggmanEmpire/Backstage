package com.eggman.backstage.ui.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.browser.AgentBrowser
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.ChoiceGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The agent's own browser: on or off, whether its scripts ask, and its stored website data. */
@Composable
internal fun BrowserSection(store: BackstageSettingsStore) {
    val core = store.core
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(core) { mutableStateOf(core?.browserTools ?: true) }
    var auto by remember(core) { mutableStateOf(core?.browserAutoApprove ?: false) }
    var confirm by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    DisposableEffect(core) {
        val stop = core?.observe { key ->
            if (key == "browser_tools") enabled = core.browserTools
            if (key == "browser_auto_approve") auto = core.browserAutoApprove
        }
        onDispose { stop?.invoke() }
    }
    SettingsSection("Agent browser", "A browser of its own for the agent. It works in the background and keeps its own sign-ins, separate from your browser.") {
        ToggleRow("Let the agent use its browser", "Open pages, fill in fields, take pictures and download files", enabled) { enabled = it; core?.browserTools = it }
        if (enabled) {
            Text("Scripts in web pages", style = MaterialTheme.typography.bodyLarge)
            ChoiceGroup(listOf(false to "Ask", true to "Auto"), auto, { auto = it; core?.browserAutoApprove = it })
            Text(if (auto) "Scripts run without asking. They can do everything you could do on a page where the agent is signed in."
                else "You see each script and its website before it runs.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("The browser refuses addresses in your local network unless you name them. Android does not let it check every connection, so a hostile website may still find a way there.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FilledTonalButton(onClick = { confirm = true }, enabled = !clearing) { Text("Clear the agent browser's data") }
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Clear the agent browser's data?") },
        text = { Text("Closes its pages, signs it out of every website, and deletes its cookies, website storage and cache. Your own browser and downloaded files are not affected.") },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                clearing = true
                scope.launch {
                    result = try { AgentBrowser.clear(context); "Cleared." }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { "Could not clear the data: ${e.message ?: e.javaClass.simpleName}" }
                    clearing = false
                }
            }) { Text("Clear") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}
