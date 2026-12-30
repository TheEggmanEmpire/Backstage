package com.eggman.backstage.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.unit.dp
import com.eggman.backstage.data.LocalMcpServer
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.mcp.StdioMcpTools
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.BackstageTextField
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The editor's rules for MCP servers in Linux. */
internal object LocalMcpLogic {
    /** Stands for a stored value: the editor never shows it. */
    const val MASK = "••••••••"
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

    class Environment(val values: Map<String, String>, val problem: String?)

    fun environmentText(environment: Map<String, String>): String = environment.keys.joinToString("\n") { "$it=$MASK" }

    /** Reads KEY=value lines. A value that still shows [MASK] keeps what [stored] has for its key. */
    fun environment(text: String, stored: Map<String, String>): Environment {
        val values = LinkedHashMap<String, String>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.trim().removePrefix("export ").trimStart()
            if (line.isEmpty()) return@forEachIndexed
            val name = line.substringBefore('=').trim()
            if ('=' !in line || !NAME.matches(name)) return Environment(values, "Line ${index + 1} is not NAME=value.")
            val value = line.substringAfter('=')
            values[name] = if (value == MASK) stored[name] ?: return Environment(values, "Line ${index + 1}: enter the value of $name.") else value
        }
        return Environment(values, null)
    }

    /** Hides everything after the first = of each line, character by character, so the cursor stays where it is. */
    fun hidden(text: String): String = text.split("\n").joinToString("\n") { line ->
        val at = line.indexOf('=')
        if (at < 0) line else line.take(at + 1) + "•".repeat(line.length - at - 1)
    }

    fun commandProblem(command: String): String? = when {
        command.isBlank() -> "Enter the command that starts the server."
        command.length > 8_000 -> "The command is too long."
        '\u0000' in command -> "The command contains a character that is not allowed."
        else -> null
    }

    /** Adds or replaces (same id) a server; a blank name becomes the program's name. */
    fun upsert(list: List<LocalMcpServer>, server: LocalMcpServer): List<LocalMcpServer> {
        val s = server.copy(id = server.id.ifBlank { UUID.randomUUID().toString().take(8) }, command = server.command.trim(),
            name = server.name.trim().ifBlank { server.command.trim().split(Regex("\\s+")).last { it.isNotEmpty() }.substringAfterLast('/').take(40) })
        return if (list.any { it.id == s.id }) list.map { if (it.id == s.id) s else it } else list + s
    }
}

/** MCP servers that run as programs in Linux, with a test and a switch per tool. */
@Composable
internal fun LocalMcpSection(store: BackstageSettingsStore) {
    val scope = rememberCoroutineScope()
    val core = store.core
    var servers by remember { mutableStateOf(core?.localMcpServers.orEmpty()) }
    var editing by remember { mutableStateOf<LocalMcpServer?>(null) }
    val status = remember { mutableStateMapOf<String, String>() }
    /** Servers whose tool list is open. */
    val tools = remember { mutableStateMapOf<String, List<String>>() }
    DisposableEffect(core) {
        val stop = core?.observe { key -> if (key == "local_mcp") servers = core.localMcpServers }
        onDispose { stop?.invoke() }
    }
    var problem by remember { mutableStateOf<String?>(null) }
    /** False when the list cannot be stored encrypted; the stored one stays as it is. */
    fun save(list: List<LocalMcpServer>): Boolean {
        try { core?.localMcpServers = list } catch (e: IllegalStateException) { problem = "Not saved. ${e.message}"; return false }
        servers = list; problem = null
        // A server that was switched off, changed or removed ends at once.
        scope.launch(Dispatchers.IO) { StdioMcpTools.shared.retain(list) }
        return true
    }
    fun test(s: LocalMcpServer) {
        status[s.id] = "Starting… The first start can take a few minutes while Linux downloads the server."
        tools.remove(s.id)
        scope.launch {
            try {
                val names = withContext(Dispatchers.IO) { StdioMcpTools.shared.connect(s) }.distinct().sorted()
                tools[s.id] = names
                status[s.id] = "Works: ${names.size} tools"
            } catch (c: CancellationException) { throw c } catch (e: Exception) { status[s.id] = "Failed: ${e.message ?: e.javaClass.simpleName}" }
        }
    }
    SettingsSection("MCP servers in Linux", "Run MCP servers as programs inside this phone's Linux and give the agent their tools. " +
        "A server can do everything Linux can do, so add only ones you trust. It starts when it is needed and stops after 10 minutes without use.") {
        if (core?.linuxTools == false) Text("Linux tools are off, so these servers are not used.", style = MaterialTheme.typography.bodySmall)
        else if (LinuxHosts.current == null) Text("Linux is not available here.", style = MaterialTheme.typography.bodySmall)
        if (servers.isEmpty()) Text("No servers yet.", style = MaterialTheme.typography.bodySmall)
        servers.forEach { s ->
            key(s.id) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToggleRow(s.name, s.command.lineSequence().first().take(120), s.enabled) { on -> save(servers.map { if (it.id == s.id) it.copy(enabled = on) else it }) }
                    status[s.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { if (tools[s.id] != null) { tools.remove(s.id); status.remove(s.id) } else test(s) }) {
                            Text(if (tools[s.id] != null) "Hide tools" else "Test and show tools")
                        }
                        TextButton(onClick = { editing = s }) { Text("Edit") }
                        TextButton(onClick = { tools.remove(s.id); status.remove(s.id); save(servers.filterNot { it.id == s.id }) }) { Text("Remove") }
                    }
                    tools[s.id]?.let { names ->
                        if (names.isEmpty()) Text("This server offers no tools.", style = MaterialTheme.typography.bodySmall)
                        names.forEach { name ->
                            ToggleRow(name, null, name !in s.disabledTools) { on ->
                                save(servers.map { if (it.id == s.id) it.copy(disabledTools = if (on) it.disabledTools - name else it.disabledTools + name) else it })
                            }
                        }
                    }
                }
            }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val e = editing
        if (e == null) FilledTonalButton(enabled = core != null, onClick = { editing = LocalMcpServer("", "", "") }) { Text("Add a server") }
        else key(e.id) {
            LocalServerEditor(e, onCancel = { editing = null }) { saved ->
                tools.remove(saved.id); status.remove(saved.id)
                // Switches changed while the editor was open stay.
                val now = servers.firstOrNull { it.id == saved.id }
                if (save(LocalMcpLogic.upsert(servers, if (now == null) saved else saved.copy(enabled = now.enabled, disabledTools = now.disabledTools)))) editing = null
            }
        }
    }
}

@Composable
private fun LocalServerEditor(initial: LocalMcpServer, onCancel: () -> Unit, onSave: (LocalMcpServer) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var command by remember { mutableStateOf(initial.command) }
    var environment by remember { mutableStateOf(LocalMcpLogic.environmentText(initial.environment)) }
    val parsed = LocalMcpLogic.environment(environment, initial.environment)
    val problem = LocalMcpLogic.commandProblem(command)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (initial.id.isEmpty()) "Add MCP server" else "Edit MCP server", style = MaterialTheme.typography.labelLarge)
        BackstageTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        BackstageTextField(command, { command = it }, Modifier.fillMaxWidth(), label = { Text("Command") }, maxLines = 4,
            isError = problem != null && command.isNotEmpty(),
            supportingText = { Text(problem?.takeIf { command.isNotEmpty() } ?: "For example: npx -y package-name, or uvx package-name. Put passwords and tokens below, not here.") })
        BackstageTextField(environment, { environment = it }, Modifier.fillMaxWidth(), label = { Text("Environment (optional)") }, minLines = 2,
            isError = parsed.problem != null, supportingText = { Text(parsed.problem ?: "One NAME=value per line. Values are hidden and stored encrypted.") },
            visualTransformation = { text -> TransformedText(AnnotatedString(LocalMcpLogic.hidden(text.text)), OffsetMapping.Identity) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled = problem == null && parsed.problem == null, onClick = {
                onSave(initial.copy(name = name, command = command, environment = parsed.values))
            }) { Text("Save") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
