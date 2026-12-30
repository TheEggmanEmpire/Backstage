package com.eggman.backstage.ui.settings

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.ui.CodeBlock
import com.eggman.backstage.ui.NumberSetting
import com.eggman.backstage.ui.SettingToggle
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.SettingBlock
import com.eggman.backstage.ui.copyToClipboard
import java.net.Inet4Address
import java.util.Locale
import kotlinx.coroutines.launch

private fun lanAddress(context: Context): String? = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
        ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
}.getOrNull()

@Composable
internal fun McpSection(store: BackstageSettingsStore, revealTools: Boolean = false) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(store.mcpEnabled) }
    var lan by remember { mutableStateOf(store.mcpLan) }
    var port by remember { mutableStateOf(store.mcpPort) }
    var token by remember { mutableStateOf(store.mcpToken) }
    var reveal by remember { mutableStateOf(false) }
    var confirmRotate by remember { mutableStateOf(false) }
    val changed = { SettingsHooks.mcpConfigChanged?.invoke(); Unit }
    // The server runs as a foreground service: without the notification permission it would run invisibly, with no
    // address and no Stop button in sight, so a refusal switches it off again.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) { enabled = false; store.mcpEnabled = false; changed() }
    }
    var tools by remember { mutableStateOf(store.mcpEnabledTools) }
    var extended by remember { mutableStateOf(store.mcpExtendedTools) }
    var showExperimental by remember(revealTools) { mutableStateOf(extended || revealTools) }

    SettingsSection("MCP server", "Lets Claude Code, Claude Desktop, Cursor or any MCP client hand tasks to Backstage " +
        "(execute_task, get_screen_state, get_device_status and more) over Streamable HTTP.") {
        ToggleRow("Enable MCP server", "Runs with a persistent notification", enabled) {
            enabled = it; store.mcpEnabled = it; changed()
            if (it && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val server by com.eggman.backstage.mcp.McpServerStatus.state.collectAsState()
        server.error?.takeIf { enabled }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Text("Tools offered to clients", style = MaterialTheme.typography.bodyLarge)
        // Every tool at once. Clients read the set on each request (tools/list, tools/call): nothing restarts.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { tools = McpToolChoices.all(); store.mcpEnabledTools = tools; showExperimental = true }) { Text("All on") }
            TextButton(onClick = { tools = emptySet(); store.mcpEnabledTools = tools; extended = false; store.mcpExtendedTools = false }) { Text("All off") }
        }
        McpToolChoices.recommended.forEach { (name, label) ->
            ToggleRow(label, name, name in tools) { on ->
                tools = if (on) tools + name else tools - name
                store.mcpEnabledTools = tools
            }
        }
        TextButton(onClick = { showExperimental = !showExperimental }) {
            Text(if (showExperimental) "Hide experimental tools" else "Experimental: low-level tools")
        }
        if (showExperimental) {
            ToggleRow(McpToolChoices.WAKE.second, McpToolChoices.WAKE.first, McpToolChoices.WAKE.first in tools) { on ->
                tools = if (on) tools + McpToolChoices.WAKE.first else tools - McpToolChoices.WAKE.first
                store.mcpEnabledTools = tools
            }
            Text("The client drives the screen step by step with these and must read the screen again after each action. " +
                "Each tool's description costs the client context tokens.", style = MaterialTheme.typography.bodySmall)
            ToggleRow("Every low-level tool", "All of the tools below, including ones added in later versions", extended) {
                extended = it; store.mcpExtendedTools = it
            }
            // Or tick single tools (grouped names such as tap_screen are listed too).
            if (!extended) McpToolChoices.lowLevel.forEach { name ->
                ToggleRow(name, null, name in tools) { on ->
                    tools = if (on) tools + name else tools - name
                    store.mcpEnabledTools = tools
                }
            }
        }
        ToggleRow("Allow access from the local network", "Off: only this phone (use adb forward from a computer)", lan) {
            lan = it; store.mcpLan = it; changed()
        }
        // Applied with a button: restarting the server on every keystroke ("8", "84", "848"...) would churn ports.
        var portDraft by remember { mutableStateOf(port) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberSetting("Port (1024–65535)", portDraft, Modifier.weight(1f)) { portDraft = it }
            FilledTonalButton(enabled = portDraft != port && portDraft in 1024..65535, onClick = {
                port = portDraft; store.mcpPort = portDraft; changed()
            }) { Text("Apply") }
        }
        Text("Access token", style = MaterialTheme.typography.bodyLarge)
        CodeBlock(if (reveal) token else token.take(6) + "•".repeat(18))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { reveal = !reveal }) { Text(if (reveal) "Hide" else "Show") }
            FilledTonalButton(onClick = { copyToClipboard(context, "Backstage token", token, sensitive = true) }) { Text("Copy") }
            FilledTonalButton(onClick = { confirmRotate = true }) { Text("New token") }
        }
        Text("The token also authorises the broadcast API. Anyone with it can control your phone — keep it private.",
            style = MaterialTheme.typography.bodySmall)
        val host = if (lan) lanAddress(context) ?: "<phone-ip>" else "127.0.0.1"
        Text("Endpoint: ${McpClientSnippets.endpoint(host, port)}", style = MaterialTheme.typography.bodyMedium)
        if (!lan) {
            Text("From a computer over USB:", style = MaterialTheme.typography.bodySmall)
            CodeBlock(McpClientSnippets.adbForward(port))
        }
        McpClientSnippets.all(host, port, token).forEach { s ->
            SettingBlock(s.title) {
                Text(s.where, style = MaterialTheme.typography.bodySmall)
                CodeBlock(if (reveal) s.body else s.body.replace(token, "<token>"))
                TextButton(onClick = { copyToClipboard(context, s.title, s.body, sensitive = true) }) { Text("Copy ${s.title} config") }
            }
        }
    }
    if (confirmRotate) AlertDialog(
        onDismissRequest = { confirmRotate = false },
        title = { Text("Create a new token?") },
        text = { Text("Connected MCP clients and automations using the old token stop working until you update them.") },
        confirmButton = { TextButton(onClick = { token = store.rotateMcpToken(); confirmRotate = false; changed() }) { Text("Create") } },
        dismissButton = { TextButton(onClick = { confirmRotate = false }) { Text("Cancel") } },
    )
}

@Composable
internal fun AutomationSection(store: BackstageSettingsStore) {
    val context = LocalContext.current
    var confirmReset by remember { mutableStateOf(false) }
    SettingsSection("Automation", "Tasker, MacroDroid, Locale-compatible apps and plain Android broadcasts.") {
        SettingBlock("Plugin") {
            Text(AutomationDocs.PLUGIN_HELP, style = MaterialTheme.typography.bodySmall)
            Text(AutomationDocs.PLUGIN_SECURITY, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { confirmReset = true }) { Text("Reset plugin signing key") }
        }
        SettingBlock("Broadcast API") {
            CodeBlock(AutomationDocs.broadcastReference(context.packageName))
            TextButton(onClick = { copyToClipboard(context, "adb example", AutomationDocs.adbExample(context.packageName, store.mcpToken), sensitive = true) }) {
                Text("Copy adb example")
            }
        }
        SettingToggle("Include result text in open broadcasts",
            "When no reply_package is given, results are broadcast to every app; turn off to send only the status",
            { store.broadcastResultText }) { store.broadcastResultText = it }
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Reset signing key?") },
        text = { Text("Every saved Tasker/MacroDroid action will stop working until you open it and save it again.") },
        confirmButton = { TextButton(onClick = { store.rotatePluginSigningSecret(); confirmReset = false }) { Text("Reset") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
    )
}

/** The MCP tool allow-list shown in Settings (names are the MCP tool names the core serves). */
internal object McpToolChoices {
    val recommended = listOf(
        "execute_task" to "Run a task",
        "get_screen_state" to "Read the screen",
        "get_device_status" to "Device status",
    )
    val WAKE = "wake_device" to "Wake the screen"

    /** Every tool the list shows ("All on"). */
    fun all(): Set<String> = (recommended.map { it.first } + WAKE.first + lowLevel).toSet()

    /**
     * Low-level tools a client may be given one by one: the registry's MCP tools (never agent-only or irreversible
     * ones) and the interoperability names (tap_screen, click_node, …). What a client finally sees also depends on
     * the device (desktop present, permissions granted).
     */
    val lowLevel: List<String> by lazy {
        com.eggman.backstage.tools.ToolRegistry.default().tools.filter { !it.agentOnly && !it.irreversible }.map { it.name } +
            com.eggman.backstage.mcp.McpAliases.all.map { it.name }
    }
}
