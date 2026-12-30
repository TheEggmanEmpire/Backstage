package com.eggman.backstage.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.files.MessageFiles
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.components.ActionButton

/** The files that go with the message, above the text field. A tap on a chip removes the file. */
@Composable
internal fun DraftFilesRow(vm: AgentViewModel, modifier: Modifier = Modifier) {
    val files by vm.draftFiles.collectAsState()
    val busy by vm.filesBusy.collectAsState()
    val adding by vm.addingFiles.collectAsState()
    if (busy) Row(modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(Modifier.weight(1f).padding(end = 12.dp, top = 4.dp, bottom = 4.dp).semantics { contentDescription = "Preparing files" })
        if (adding) ActionButton(Icons.Default.Close, "Stop adding files", vm::stopAddingFiles)
    }
    if (files.isEmpty()) return
    FlowRow(modifier.fillMaxWidth().heightIn(max = 112.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { name ->
            InputChip(
                selected = false, enabled = !busy, onClick = { vm.removeDraftFile(name) },
                modifier = Modifier.widthIn(max = 240.dp).semantics { contentDescription = "Remove file $name" },
                label = { Text(name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
                leadingIcon = { Icon(if (MessageFiles.isImage(name)) Icons.Default.Image else Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(18.dp)) },
                trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(18.dp)) },
            )
        }
    }
}
