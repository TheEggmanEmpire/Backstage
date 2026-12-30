package com.eggman.backstage.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.eggman.backstage.linux.LinuxHost
import com.eggman.backstage.linux.LinuxHosts
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.ChoiceGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The agent's Linux tools: on or off, asking or Auto, which container, and the phone functions for scripts. */
@Composable
internal fun LinuxToolsSection(store: BackstageSettingsStore) {
    val settings = store.core
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(settings) {
        val unregister = settings?.observe { if (it.startsWith("linux_")) revision++ } ?: {}
        onDispose { unregister() }
    }
    SettingsSection("Linux tools", "The agent can run commands and edit files in the Linux installed on this phone. Each chat gets a folder of its own there.") {
        key(revision) {
            val on = settings?.linuxTools ?: true
            val auto = settings?.linuxAutoApprove ?: false
            ToggleRow("Linux tools", "Off: the agent cannot use Linux.", on) { settings?.linuxTools = it; revision++ }
            if (on) {
                Text("Run Linux commands without asking", style = MaterialTheme.typography.bodyLarge)
                ChoiceGroup(listOf(false to "Ask", true to "Auto"), auto, { settings?.linuxAutoApprove = it; revision++ })
                Text(approvalText(auto, LinuxHosts.current?.privileged == true), style = MaterialTheme.typography.bodySmall)
                ContainerChoice(settings?.linuxContainer.orEmpty()) { settings?.linuxContainer = it; revision++ }
                ToggleRow("Phone commands in Linux", "Scripts can call the agent's phone functions with the command \"phone\". Each call follows the same approvals as the agent itself.",
                    settings?.linuxPhoneCommands ?: true) { settings?.linuxPhoneCommands = it; revision++ }
            }
        }
    }
}

internal fun approvalText(auto: Boolean, privileged: Boolean): String {
    val reach = if (privileged) "They run as Android's shell user, which can also change Android settings and apps."
        else "They can use the internet and the phone folders you gave to Linux."
    return if (auto) "Auto: the agent runs any Linux command and reads, changes or deletes any file Linux can reach, without asking. $reach " +
        "Folder rules still apply. Tasks started by someone else's message always ask."
    else "Ask: you see and approve each command, and each file outside the agent's own folders. Files in the chat's own folder need no question. $reach"
}

/** What is known about the installed containers. */
private sealed interface Containers {
    data object Loading : Containers
    data class Known(val list: List<LinuxHost.Container>) : Containers
    data class Problem(val text: String) : Containers
}

@Composable
private fun ContainerChoice(chosen: String, onChoose: (String) -> Unit) {
    var containers by remember { mutableStateOf<Containers>(Containers.Loading) }
    val host = LinuxHosts.current
    LaunchedEffect(host) {
        containers = if (host == null) Containers.Problem("Linux is not part of this build.")
        else try {
            Containers.Known(withContext(Dispatchers.IO) { host.containers() }.filter { it.installed })
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            Containers.Problem("Linux does not answer: ${e.message ?: e.javaClass.simpleName}. Open the Linux page to start it.")
        }
    }
    Text("Linux for the agent", style = MaterialTheme.typography.bodyLarge)
    when (val c = containers) {
        Containers.Loading -> Text("Looking for installed Linux…", style = MaterialTheme.typography.bodySmall)
        is Containers.Problem -> Text(c.text, style = MaterialTheme.typography.bodySmall)
        is Containers.Known -> if (c.list.isEmpty()) {
            Text("No Linux is installed yet. Install one on the Linux page.", style = MaterialTheme.typography.bodySmall)
        } else {
            ChoiceGroup(listOf("" to "Automatic") + c.list.map { it.id to it.name }, chosen, onChoose)
            Text(if (chosen.isNotEmpty() && c.list.none { it.id == chosen }) "The chosen Linux is not installed. The agent uses the running one, else the first one."
                else "Automatic uses the running Linux, else the first one.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
