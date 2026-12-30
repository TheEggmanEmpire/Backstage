package com.eggman.backstage.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.eggman.backstage.ui.BackstageCard
import com.eggman.backstage.ui.components.ActionButton

internal val STAGE_BUTTON = Modifier.size(40.dp)
internal val STAGE_PICTURE_RADIUS = 12.dp

/** The container of the live desktop and of the per-app screens above or beside the conversation. */
@Composable
internal fun StageCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    BackstageCard(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }

/** Its title with the state below, and its [actions]: beside the title, or on a line of their own where that leaves no room for it. */
@Composable
internal fun StageHeader(icon: ImageVector, title: String, status: String?, actions: @Composable () -> Unit) = Layout(content = {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
}, modifier = Modifier.fillMaxWidth()) { (titleBox, actionBox), constraints ->
    val width = constraints.maxWidth
    val buttons = actionBox.measure(Constraints(maxWidth = width))
    val gap = 8.dp.roundToPx()
    val beside = width - buttons.width - gap
    // The icon with its gap, and a word or two of the title.
    val sameLine = beside >= 36.dp.roundToPx() + 72.sp.roundToPx()
    val text = titleBox.measure(Constraints(maxWidth = if (sameLine) beside else width))
    val least = 48.dp.roundToPx()
    val first = maxOf(text.height, least, if (sameLine) buttons.height else 0)
    layout(width, if (sameLine) first else first + buttons.height) {
        text.placeRelative(0, (first - text.height) / 2)
        buttons.placeRelative(width - buttons.width, if (sameLine) (first - buttons.height) / 2 else first)
    }
}

@Composable
internal fun CollapseButton(collapsed: Boolean, expand: String, collapse: String, onChange: (Boolean) -> Unit) =
    ActionButton(if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess, if (collapsed) expand else collapse, { onChange(!collapsed) }, STAGE_BUTTON)
