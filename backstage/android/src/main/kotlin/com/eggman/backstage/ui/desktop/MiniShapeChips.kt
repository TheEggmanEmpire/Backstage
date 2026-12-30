package com.eggman.backstage.ui.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.eggman.backstage.host.DesktopHostExtras
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.extras
import com.eggman.backstage.ui.components.ChoiceGroup
import com.eggman.backstage.ui.components.SettingBlock

/**
 * Mini window shape toggle: rounded rectangle (default; grip bar, taps reach the desktop) or circle (a bubble
 * viewport showing the centre of the desktop; drag, pinch to resize, tap for controls). The host persists the
 * choice and applies it at once; nothing is shown without the Dextop glue.
 */
@Composable
fun MiniShapeChips() {
    val extras = DesktopHosts.extras() ?: return
    var shape by remember { mutableStateOf(runCatching { extras.miniShape() }.getOrDefault(DesktopHostExtras.SHAPE_ROUNDED)) }
    SettingBlock("Mini window shape",
        if (shape == DesktopHostExtras.SHAPE_CIRCLE) "Circle: shows the centre of the desktop. Drag to move, pinch to resize, tap for controls."
        else "Rounded: the whole desktop with a grip bar; taps on it reach the desktop.") {
        ChoiceGroup(listOf(DesktopHostExtras.SHAPE_ROUNDED to "Rounded", DesktopHostExtras.SHAPE_CIRCLE to "Circle"), shape, {
            if (runCatching { extras.setMiniShape(it) }.getOrDefault(false)) shape = it
        })
    }
}
