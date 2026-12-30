package com.eggman.backstage.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.eggman.backstage.data.Computer
import com.eggman.backstage.linux.ComputerError
import com.eggman.backstage.linux.HostKey
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.linux.LinuxShell
import com.eggman.backstage.linux.SshClient
import com.eggman.backstage.linux.SshTarget
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.BackstageTextField
import com.eggman.backstage.ui.components.ChoiceGroup
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The editor's rules for computers. */
internal object ComputersLogic {
    /** Adds or replaces (same id) a computer. Another address is another machine: its host key has to be confirmed again. */
    fun upsert(list: List<Computer>, computer: Computer): List<Computer> {
        val before = list.firstOrNull { it.id == computer.id }
        val host = SshTarget.host(computer.host)
        val c = computer.copy(
            id = computer.id.ifBlank { UUID.randomUUID().toString().take(8) }, name = computer.name.trim().ifBlank { host }, host = host,
            knownHosts = if (before != null && SshTarget.host(before.host) == host && before.port == computer.port) before.knownHosts else "",
        )
        return if (before != null) list.map { if (it.id == c.id) c else it } else list + c
    }

    /** The command that shows the fingerprint of [key] on the computer itself. */
    fun fingerprintCommand(key: HostKey, windows: Boolean): String {
        val name = "ssh_host_" + when { key.type.startsWith("ecdsa-") -> "ecdsa"; key.type == "ssh-rsa" -> "rsa"; else -> "ed25519" } + "_key.pub"
        return "ssh-keygen -lf " + if (windows) "C:\\ProgramData\\ssh\\$name" else "/etc/ssh/$name"
    }

    /** What the user has to know before confirming [keys], or null when they are the confirmed ones. */
    fun question(c: Computer, keys: List<HostKey>): String? {
        val known = SshTarget.keys(c, c.knownHosts)
        return when {
            known.isEmpty() -> "Compare this with the fingerprint on the computer itself. Confirm only if they match."
            keys.any { it in known } && keys.none { k -> known.any { it.type == k.type && it.key != k.key } } -> null
            else -> "Careful: this is NOT the key you confirmed before. Confirm it only if you know why, for example after the computer was reinstalled. Otherwise another machine may be answering in its place."
        }
    }
}

/** The user's computers the agent can reach over SSH. */
@Composable
internal fun ComputersSection(store: BackstageSettingsStore) {
    val scope = rememberCoroutineScope()
    val core = store.core
    var computers by remember { mutableStateOf(core?.computers.orEmpty()) }
    var auto by remember { mutableStateOf(core?.computersAutoApprove == true) }
    var editing by remember { mutableStateOf<Computer?>(null) }
    var removing by remember { mutableStateOf<Computer?>(null) }
    val status = remember { mutableStateMapOf<String, String>() }
    /** Host keys that wait for the user's decision, with what to tell the user and the computer they were shown by. */
    val offered = remember { mutableStateMapOf<String, Triple<Computer, HostKey, String>>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var needsClient by remember { mutableStateOf(false) }
    DisposableEffect(core) {
        val stop = core?.observe { key ->
            if (key == "computers") computers = core.computers
            if (key == "computers_auto_approve") auto = core.computersAutoApprove
        }
        onDispose { stop?.invoke() }
    }
    /** False when the list cannot be stored encrypted; the stored one stays as it is. */
    fun save(list: List<Computer>): Boolean = try {
        core?.computers = list
        computers = list; problem = null
        true
    } catch (e: IllegalStateException) { problem = "Not saved. ${e.message}"; false }
    fun work(id: String, begin: String, block: suspend (SshClient) -> String?) {
        status[id] = begin
        scope.launch {
            try {
                val line = withContext(Dispatchers.IO) {
                    val host = LinuxHosts.current
                    val shell = LinuxShell.open(host, core?.linuxContainer.orEmpty())
                    block(SshClient(host!!, shell.containerId))
                }
                if (line == null) status.remove(id) else status[id] = line
            } catch (c: CancellationException) { throw c } catch (e: Exception) {
                if ((e as? ComputerError)?.sshMissing == true) needsClient = true
                status[id] = e.message ?: e.javaClass.simpleName
            }
        }
    }
    suspend fun check(client: SshClient, c: Computer): String {
        val r = client.run(c, if (c.windows) "Write-Output ready" else "echo ready", 60)
        return if (r.exitCode == 0 && "ready" in r.output) "Works: signed in as ${c.user}."
            else if (r.timedOut) "Signed in, but the computer did not answer in time." else "Signed in, but a test command failed: ${r.output.takeLast(300)}"
    }
    fun connect(c: Computer) {
        offered.remove(c.id)
        work(c.id, "Asking the computer for its key…") { client ->
            val keys = client.scan(c)
            val question = ComputersLogic.question(c, keys)
            if (question == null) check(client, c)
            else { withContext(Dispatchers.Main) { offered[c.id] = Triple(c, SshTarget.toConfirm(keys), question) }; null }
        }
    }
    SettingsSection("Your computers", "Computers with an SSH server that the agent can run commands on and exchange files with. " +
        "On a Mac switch on Remote Login; on Windows install OpenSSH Server. Passwords and keys are stored encrypted on this phone.") {
        if (core?.linuxTools == false) Text("Linux tools are off. The agent needs them to reach your computers.", style = MaterialTheme.typography.bodySmall)
        else if (LinuxHosts.current == null) Text("Linux is not available here. The agent needs it to reach your computers.", style = MaterialTheme.typography.bodySmall)
        if (computers.isEmpty()) Text("No computers yet.", style = MaterialTheme.typography.bodySmall)
        computers.forEach { c ->
            key(c.id) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ToggleRow(c.name, SshTarget.address(c) + if (c.knownHosts.isBlank()) " · not confirmed yet" else "", c.enabled) { on ->
                        save(computers.map { if (it.id == c.id) it.copy(enabled = on) else it })
                    }
                    status[c.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    offered[c.id]?.let { (asked, shown, question) ->
                        Text(question, style = MaterialTheme.typography.bodyMedium)
                        SelectionContainer { Text("${shown.label}  ${shown.fingerprint}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                        Text("On the computer: " + ComputersLogic.fingerprintCommand(shown, c.windows), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = {
                                offered.remove(c.id)
                                // Only for the address the key came from.
                                if (SshTarget.address(asked) == SshTarget.address(c)) {
                                    val confirmed = c.copy(knownHosts = SshTarget.knownHosts(c, listOf(shown)))
                                    if (save(computers.map { if (it.id == c.id) confirmed else it })) work(c.id, "Signing in…") { client -> check(client, confirmed) }
                                }
                            }) { Text("It matches: confirm") }
                            TextButton(onClick = { offered.remove(c.id) }) { Text("Cancel") }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { connect(c) }) { Text("Connect") }
                        if (c.knownHosts.isNotBlank()) TextButton(onClick = { work(c.id, "Signing in…") { client -> check(client, c) } }) { Text("Test") }
                        TextButton(onClick = { editing = c }) { Text("Edit") }
                        TextButton(onClick = { removing = c }) { Text("Remove") }
                    }
                }
            }
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (needsClient) {
            Text("Linux on this phone has no SSH client yet.", style = MaterialTheme.typography.bodyMedium)
            FilledTonalButton(onClick = {
                needsClient = false
                work(INSTALL, "Installing the SSH client…") { client ->
                    val r = client.install()
                    if (r.ok) "The SSH client is installed. Press Connect again." else { needsClient = true; "The installation failed: ${r.output.takeLast(600)}" }
                }
            }) { Text("Install the SSH client") }
        }
        status[INSTALL]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        val e = editing
        if (e == null) FilledTonalButton(enabled = core != null, onClick = { editing = Computer("", "", "", "") }) { Text("Add a computer") }
        else key(e.id) {
            ComputerEditor(e, onCancel = { editing = null }) { saved ->
                status.remove(saved.id); offered.remove(saved.id)
                val now = computers.firstOrNull { it.id == saved.id }
                if (save(ComputersLogic.upsert(computers, if (now == null) saved else saved.copy(enabled = now.enabled)))) editing = null
            }
        }
    }
    SettingsSection("Run commands on computers without asking") {
        ChoiceGroup(listOf(false to "Ask each time", true to "Auto"), auto, { auto = it; core?.computersAutoApprove = it })
        Text(if (auto) "The agent runs any command and reads, replaces and deletes any file on the computers above without asking, with the rights of the user you entered. " +
            "Tasks that someone else's message started still ask."
            else "You see and approve every command and every file the agent reads or writes on your computers.", style = MaterialTheme.typography.bodySmall)
    }
    removing?.let { c ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${c.name}?") },
            text = { Text("Its address, sign-in and confirmed key are deleted from this phone. Nothing changes on the computer.") },
            confirmButton = { TextButton(onClick = { removing = null; status.remove(c.id); offered.remove(c.id); save(computers.filterNot { it.id == c.id }) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

private const val INSTALL = "install"

@Composable
private fun ComputerEditor(initial: Computer, onCancel: () -> Unit, onSave: (Computer) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var host by remember { mutableStateOf(initial.host) }
    var port by remember { mutableStateOf(initial.port.toString()) }
    var user by remember { mutableStateOf(initial.user) }
    var withKey by remember { mutableStateOf(initial.privateKey.isNotBlank()) }
    // Stored secrets are never shown: an empty field keeps them.
    var password by remember { mutableStateOf("") }
    var privateKey by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var windows by remember { mutableStateOf(initial.windows) }
    val result = initial.copy(
        name = name, host = host, port = port.toIntOrNull() ?: 0, user = user.trim(), windows = windows,
        password = if (withKey) "" else password.ifEmpty { initial.password },
        privateKey = if (withKey) privateKey.ifBlank { initial.privateKey } else "",
        passphrase = if (!withKey) "" else if (privateKey.isBlank()) passphrase.ifEmpty { initial.passphrase } else passphrase,
    )
    val hidden = PasswordVisualTransformation()
    val secret = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(if (initial.id.isEmpty()) "Add a computer" else "Edit computer", style = MaterialTheme.typography.labelLarge)
        BackstageTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        val hostProblem = if (host.isEmpty()) null else SshTarget.hostProblem(host)
        BackstageTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("Address") }, singleLine = true, isError = hostProblem != null,
            supportingText = { Text(hostProblem ?: "IP address or host name") })
        BackstageTextField(port, { port = it.filter(Char::isDigit).take(5) }, Modifier.fillMaxWidth(), label = { Text("Port") }, singleLine = true,
            isError = result.port !in 1..65535, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        val userProblem = if (user.isEmpty()) null else SshTarget.userProblem(user.trim())
        BackstageTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("User name on the computer") }, singleLine = true, isError = userProblem != null,
            supportingText = userProblem?.let { { Text(it) } })
        ChoiceGroup(listOf(false to "Password", true to "Private key"), withKey, { withKey = it })
        if (withKey) {
            BackstageTextField(privateKey, { privateKey = it }, Modifier.fillMaxWidth(), label = { Text("Private key text") }, minLines = 2, maxLines = 4, visualTransformation = hidden,
                keyboardOptions = secret, supportingText = { Text(if (initial.privateKey.isBlank()) "Paste the whole key file, from -----BEGIN to -----END." else "A key is stored. Paste another one to replace it.") })
            BackstageTextField(passphrase, { passphrase = it }, Modifier.fillMaxWidth(), label = { Text("Passphrase of the key (optional)") }, singleLine = true, visualTransformation = hidden,
                keyboardOptions = secret, supportingText = if (initial.passphrase.isEmpty() || privateKey.isNotBlank()) null else { { Text("Stored. Leave empty to keep it.") } })
        } else BackstageTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Password on the computer") }, singleLine = true, visualTransformation = hidden,
            keyboardOptions = secret, supportingText = if (initial.password.isEmpty()) null else { { Text("Stored. Leave empty to keep it.") } })
        ToggleRow("Windows", "Commands run in PowerShell.", windows) { windows = it }
        val problem = SshTarget.problem(result)
        if (problem != null && host.isNotEmpty() && user.isNotEmpty()) Text(problem, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(enabled = problem == null, onClick = { onSave(result) }) { Text("Save") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}
