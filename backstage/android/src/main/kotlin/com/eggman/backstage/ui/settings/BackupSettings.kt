package com.eggman.backstage.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.data.SettingsBackup
import com.eggman.backstage.ui.components.BackstageProgress
import com.eggman.backstage.ui.components.ListRow
import com.eggman.backstage.ui.icon
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BackupSetupSettings(onOpenSetup: () -> Unit) {
    SettingsSection("Backup") {
        val context = LocalContext.current
        val backupScope = rememberCoroutineScope()
        var backupBusy by remember { mutableStateOf(false) }
        var backupMessage by remember { mutableStateOf<String?>(null) }
        var confirmExport by remember { mutableStateOf(false) }
        var confirmImport by remember { mutableStateOf(false) }

        fun transferBackup(uri: Uri, exporting: Boolean) {
            backupBusy = true
            backupScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        if (exporting) {
                            context.contentResolver.openOutputStream(uri, "wt")?.use { SettingsBackup.export(context, it) }
                                ?: error("Could not open the destination file")
                        } else {
                            context.contentResolver.openInputStream(uri)?.use { SettingsBackup.import(context, it) }
                                ?: error("Could not open the backup file")
                        }
                    }
                    backupMessage = (if (exporting) "Exported " else "Imported ") + result.summary() +
                        if (exporting) "" else " Restart Backstage (fully close it, then reopen it) to reload settings and schedules."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    backupMessage = "Backup failed: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    backupBusy = false
                }
            }
        }

        val backupExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) transferBackup(uri, exporting = true)
        }
        val backupImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) transferBackup(uri, exporting = false)
        }
        Text("Save or restore all Backstage, desktop and Linux settings, API keys and tokens, and your own skills as a .zip file. Skills synced from GitHub are downloaded again after import; skills too large for the backup are left out with a warning.", style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { confirmExport = true }, enabled = !backupBusy) { Text("Export settings") }
            FilledTonalButton(onClick = { confirmImport = true }, enabled = !backupBusy) { Text("Import settings") }
        }
        if (backupBusy) BackstageProgress(Modifier.fillMaxWidth())
        backupMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (confirmExport) AlertDialog(
            onDismissRequest = { confirmExport = false },
            title = { Text("Export settings?") },
            text = { Text("This file contains your AI API keys and tokens in readable plaintext. Anyone with the file can use them. Keep it private and store it securely.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmExport = false
                    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT))
                    backupExporter.launch("backstage-settings-$stamp.zip")
                }) { Text("Export") }
            },
            dismissButton = { TextButton(onClick = { confirmExport = false }) { Text("Cancel") } },
        )
        if (confirmImport) AlertDialog(
            onDismissRequest = { confirmImport = false },
            title = { Text("Import settings?") },
            text = { Text("Importing replaces all current settings and user skills with the backup. Only choose a file you trust. Restart Backstage after importing.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmImport = false
                    backupImporter.launch(arrayOf("application/zip", "application/octet-stream"))
                }) { Text("Choose backup") }
            },
            dismissButton = { TextButton(onClick = { confirmImport = false }) { Text("Cancel") } },
        )
    }
    SettingsSection("Setup", "The desktop needs Stellar or Shizuku Plus.") {
        ListRow("Setup checklist", icon = Icons.Outlined.Checklist, onClick = onOpenSetup)
        com.eggman.backstage.ui.components.PrivilegeManagerButtons()
    }
}
