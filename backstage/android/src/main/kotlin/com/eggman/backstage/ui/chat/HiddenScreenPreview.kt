package com.eggman.backstage.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.hidden
import kotlinx.coroutines.delay

@Composable
internal fun HiddenScreenPreview(owner: String, title: String, modifier: Modifier = Modifier, height: Dp) {
    if (DesktopHosts.hidden() == null) return
    var expanded by remember(owner) { mutableStateOf(false) }
    HiddenScreenImage(owner, title, modifier.height(height).fillMaxWidth(), 300, active = !expanded) {
        expanded = true
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(title) },
        text = { HiddenScreenImage(owner, title, Modifier.height(440.dp).fillMaxWidth(), 840, active = true) },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text("Close") } },
    )
}

@Composable
private fun HiddenScreenImage(
    owner: String, label: String, modifier: Modifier, maxSide: Int, active: Boolean, open: (() -> Unit)? = null,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var visible by remember { mutableStateOf(false) }
    var bitmap by remember(owner) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(owner, visible, lifecycle, active, maxSide) {
        if (!visible || !lifecycle.isAtLeast(Lifecycle.State.STARTED) || !active) {
            bitmap = null
            return@LaunchedEffect
        }
        while (true) {
            val screen = DesktopHosts.hidden()?.hiddenScreens()?.firstOrNull { it.owner == owner }
            bitmap = screen?.captureFrame(maxSide)
            delay(1_000)
        }
    }
    val frame = bitmap
    DisposableEffect(frame) { onDispose { frame?.recycle() } }
    Box(modifier.onGloballyPositioned { coordinates ->
        val rect = coordinates.boundsInWindow()
        visible = rect.width > 0 && rect.height > 0
    }, contentAlignment = Alignment.Center) {
        if (frame != null) Image(frame.asImageBitmap(), label,
            if (open == null) Modifier else Modifier.clickable(onClickLabel = "Enlarge hidden screen", onClick = open))
        else Text(if (open == null) "The hidden screen has no visible frame." else label)
    }
}
