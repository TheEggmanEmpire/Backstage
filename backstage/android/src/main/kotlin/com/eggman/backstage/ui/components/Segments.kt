package com.eggman.backstage.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ParentDataModifierNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

internal val GROUP_OUTER_RADIUS = 20.dp
internal val GROUP_INNER_RADIUS = 4.dp
internal val GROUP_GAP = 2.dp
private val INSET_HORIZONTAL = 16.dp
private val INSET_VERTICAL = 14.dp
private val SPACING = 10.dp

/** The shape of item [index] of [count] in a segmented list that a lazy list lays out. */
internal fun segmentShape(index: Int, count: Int): RoundedCornerShape {
    val top = if (index == 0) GROUP_OUTER_RADIUS else GROUP_INNER_RADIUS
    val bottom = if (index == count - 1) GROUP_OUTER_RADIUS else GROUP_INNER_RADIUS
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** Marks a child of [SegmentedGroup] that is a segment of its own. [attached]: a group lays it out, so it fills the segment. */
internal class SegmentMark { var attached = false }

private data class SegmentElement(val mark: SegmentMark) : ModifierNodeElement<SegmentNode>() {
    override fun create() = SegmentNode(mark)
    override fun update(node: SegmentNode) { node.mark = mark }
}

private class SegmentNode(var mark: SegmentMark) : Modifier.Node(), ParentDataModifierNode {
    override fun Density.modifyParentData(parentData: Any?): Any = mark
}

/** The row's own padding: the segment's inset inside a group, almost none anywhere else (the surroundings have theirs). */
private fun Modifier.segmentPadding(mark: SegmentMark, vertical: Dp): Modifier = layout { measurable, constraints ->
    val h = if (mark.attached) INSET_HORIZONTAL.roundToPx() else 0
    val v = if (mark.attached) vertical.roundToPx() else 4.dp.roundToPx()
    val placeable = measurable.measure(constraints.offset(-2 * h, -2 * v))
    layout(constraints.constrainWidth(placeable.width + 2 * h), constraints.constrainHeight(placeable.height + 2 * v)) { placeable.place(h, v) }
}

private fun Constraints.constrainWidth(width: Int) = width.coerceIn(minWidth, maxWidth)
private fun Constraints.constrainHeight(height: Int) = height.coerceIn(minHeight, maxHeight)

/** One segment as [SegmentedGroup] placed it. */
private class Segment(val top: Float, val bottom: Float)

/**
 * Rows that belong together as a soft segmented list: outer corners 20 dp, inner ones 4 dp, 2 dp apart. Rows made for it
 * ([ListRow], [SwitchRow], [SettingBlock]) are a segment each; everything else between two of them shares one, padded.
 * So a section can mix rows with plain texts, fields and buttons.
 */
@Composable
fun SegmentedGroup(
    modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainerLow, content: @Composable () -> Unit,
) {
    val segments = remember { androidx.compose.runtime.mutableStateOf(emptyList<Segment>(), androidx.compose.runtime.neverEqualPolicy()) }
    Layout(content, modifier.fillMaxWidth().clip(RoundedCornerShape(GROUP_OUTER_RADIUS)).drawBehind {
        val all = segments.value
        all.forEachIndexed { i, segment ->
            val top = CornerRadius((if (i == 0) GROUP_OUTER_RADIUS else GROUP_INNER_RADIUS).toPx())
            val bottom = CornerRadius((if (i == all.lastIndex) GROUP_OUTER_RADIUS else GROUP_INNER_RADIUS).toPx())
            drawPath(Path().apply { addRoundRect(RoundRect(0f, segment.top, size.width, segment.bottom, top, top, bottom, bottom)) }, color)
        }
    }) { measurables, constraints ->
        val inset = INSET_HORIZONTAL.roundToPx()
        val insetVertical = INSET_VERTICAL.roundToPx()
        val gap = GROUP_GAP.roundToPx()
        val spacing = SPACING.roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth)
        fun measure(m: Measurable): Pair<SegmentMark?, Placeable> {
            val mark = m.parentData as? SegmentMark
            mark?.attached = true
            return mark to m.measure(if (mark != null) loose.copy(minWidth = if (loose.hasBoundedWidth) loose.maxWidth else 0) else loose.offset(-2 * inset))
        }
        val children = measurables.map(::measure).filter { it.second.height > 0 }
        val places = ArrayList<Triple<Placeable, Int, Int>>(children.size)
        val placed = ArrayList<Segment>()
        var y = 0
        var i = 0
        while (i < children.size) {
            if (placed.isNotEmpty()) y += gap
            val start = y
            val (mark, placeable) = children[i]
            if (mark != null) {
                places += Triple(placeable, 0, y)
                y += placeable.height
                i++
            } else {
                y += insetVertical
                var first = true
                while (i < children.size && children[i].first == null) {
                    if (!first) y += spacing
                    first = false
                    places += Triple(children[i].second, inset, y)
                    y += children[i].second.height
                    i++
                }
                y += insetVertical
            }
            placed += Segment(start.toFloat(), y.toFloat())
        }
        segments.value = placed
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else children.maxOfOrNull { it.second.width + 2 * inset } ?: 0
        layout(width, y.coerceAtLeast(constraints.minHeight)) { places.forEach { (p, x, top) -> p.placeRelative(x, top) } }
    }
}

@Composable
private fun rememberSegment(): SegmentMark = remember { SegmentMark() }

/** Heading of a group of rows, in the accent colour. [action] sits at its end. */
@Composable
fun GroupHeading(title: String, modifier: Modifier = Modifier, detail: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = if (action == null) 16.dp else 0.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}

@Composable
private fun RowTexts(title: String, detail: String?, detailLines: Int, modifier: Modifier, problem: String? = null) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = detailLines, overflow = TextOverflow.Ellipsis)
        if (!problem.isNullOrEmpty()) Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }

/** A row of a [SegmentedGroup]: [leading], title, detail and what is wrong ([problem]), [trailing]. The whole row is the tap target of [onClick]. */
@Composable
fun ListRow(
    title: String, modifier: Modifier = Modifier, detail: String? = null, icon: ImageVector? = null, enabled: Boolean = true,
    detailLines: Int = Int.MAX_VALUE, problem: String? = null, onClickLabel: String? = null, onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = icon?.let { { RowIcon(it) } }, trailing: (@Composable () -> Unit)? = null,
) {
    val mark = rememberSegment()
    Row(
        modifier.then(SegmentElement(mark)).then(if (onClick != null) Modifier.clickable(enabled, onClickLabel, Role.Button, onClick = onClick) else Modifier)
            .segmentPadding(mark, 10.dp).fillMaxWidth().heightIn(min = 40.dp).alpha(if (enabled) 1f else 0.38f),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        RowTexts(title, detail, detailLines, Modifier.weight(1f), problem)
        trailing?.invoke()
    }
}

@Composable
private fun RowIcon(icon: ImageVector) = Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)

/** The switch of every setting: a check mark on the thumb while it is on. */
@Composable
fun BackstageSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    Switch(checked, onCheckedChange, modifier, enabled = enabled,
        thumbContent = if (checked) { { Icon(Icons.Rounded.Check, null, Modifier.size(SwitchDefaults.IconSize)) } } else null)

/** An on/off row: a tap anywhere on it toggles. */
@Composable
fun SwitchRow(title: String, detail: String?, checked: Boolean, enabled: Boolean = true, icon: ImageVector? = null, onChange: (Boolean) -> Unit) {
    val mark = rememberSegment()
    Row(
        SegmentElement(mark).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .segmentPadding(mark, 10.dp).fillMaxWidth().heightIn(min = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) RowIcon(icon)
        RowTexts(title, detail, Int.MAX_VALUE, Modifier.weight(1f).alpha(if (enabled) 1f else 0.38f))
        BackstageSwitch(checked, null, enabled = enabled)
    }
}

/** One setting that is more than a row, as a segment of its own: title, controls and an explanation. */
@Composable
fun SettingBlock(title: String?, detail: String? = null, icon: ImageVector? = null, content: @Composable ColumnScope.() -> Unit = {}) {
    val mark = rememberSegment()
    Row(SegmentElement(mark).segmentPadding(mark, INSET_VERTICAL).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (icon != null) RowIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SPACING)) {
            if (title != null) Text(title, style = MaterialTheme.typography.bodyLarge)
            content()
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
