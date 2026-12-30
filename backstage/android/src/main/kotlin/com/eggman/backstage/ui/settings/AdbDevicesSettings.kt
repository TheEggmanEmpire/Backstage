package com.eggman.backstage.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.eggman.backstage.ui.ToggleRow
import com.eggman.backstage.ui.components.ChoiceGroup

/** Other Android devices the agent can reach over ADB. */
@Composable
internal fun AdbDevicesSection(store: BackstageSettingsStore) {
    val core = store.core
    var on by remember { mutableStateOf(core?.adbDevices != false) }
    var auto by remember { mutableStateOf(core?.adbDevicesAutoApprove == true) }
    DisposableEffect(core) {
        val stop = core?.observe { key ->
            if (key == "adb_devices") on = core.adbDevices
            if (key == "adb_devices_auto_approve") auto = core.adbDevicesAutoApprove
        }
        onDispose { stop?.invoke() }
    }
    SettingsSection("Other Android devices", "Your other phones, tablets and TVs in the same network. On the other device switch on Developer options → Wireless debugging, " +
        "open Pair device with pairing code there, and ask the agent to pair with it.") {
        ToggleRow("Use other Android devices over ADB", "The agent can find and pair devices, run commands, install apps, copy files and look at the screen when you ask for it.", on, enabled = core != null) {
            on = it; core?.adbDevices = it
        }
        if (core?.linuxTools == false) Text("Linux tools are off. The agent needs them for other devices.", style = MaterialTheme.typography.bodySmall)
        if (on) {
            ChoiceGroup(listOf(false to "Ask each time", true to "Auto"), auto, { auto = it; core?.adbDevicesAutoApprove = it })
            Text(if (auto) "The agent runs any command on paired devices without asking. Pairing a new device and tasks that someone else's message started still ask."
                else "You see and approve every command, file and screenshot. With Auto on for Linux, a Linux command could also use a paired device.", style = MaterialTheme.typography.bodySmall)
        }
        Text("To take the access back, remove this phone under Wireless debugging → Paired devices on the other device.", style = MaterialTheme.typography.bodySmall)
    }
}
