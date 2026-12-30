package com.eggman.backstage.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How much an [ActionButton] stands out. */
enum class Emphasis { PLAIN, TONAL, FILLED, DANGER }

/** An icon button whose shape gives way under the finger. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ActionButton(
    icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, emphasis: Emphasis = Emphasis.PLAIN, enabled: Boolean = true,
) {
    val content: @Composable () -> Unit = { Icon(icon, description) }
    val shapes = IconButtonDefaults.shapes()
    when (emphasis) {
        Emphasis.PLAIN -> IconButton(onClick, shapes, modifier, enabled, content = content)
        Emphasis.TONAL -> FilledTonalIconButton(onClick, shapes, modifier, enabled, content = content)
        Emphasis.FILLED -> FilledIconButton(onClick, shapes, modifier, enabled, content = content)
        Emphasis.DANGER -> FilledIconButton(onClick, shapes, modifier, enabled, IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer), content = content)
    }
}

/** A small tonal circle behind an icon. */
@Composable
fun IconBadge(icon: ImageVector, modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.secondaryContainer,
    tint: Color = MaterialTheme.colorScheme.onSecondaryContainer, size: Dp = 36.dp) =
    Surface(modifier.size(size), CircleShape, container, tint) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(size * 0.55f)) }
    }

/** A short read-only label on a rounded background. */
@Composable
fun StatusPill(label: String, modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.secondaryContainer,
    tint: Color = MaterialTheme.colorScheme.onSecondaryContainer) =
    Surface(modifier, CircleShape, container, tint) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 3.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
