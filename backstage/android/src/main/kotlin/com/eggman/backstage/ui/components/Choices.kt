package com.eggman.backstage.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TonalToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/** Splits items of [widths] into lines of at most [available], [gap] apart: the index of each line's first item. */
internal fun lineStarts(widths: List<Int>, available: Int, gap: Int): List<Int> = buildList {
    var used = 0
    widths.forEachIndexed { i, width ->
        if (i == 0 || used + gap + width > available) { add(i); used = width } else used += gap + width
    }
}

/**
 * One of a few: connected buttons, the chosen one filled and round. When they do not fit in one line they wrap, and every
 * full line spans the width, so large text and narrow windows cut nothing off. [describe] is what a screen reader says.
 */
@Composable
fun <T> ChoiceGroup(
    choices: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    describe: ((T) -> String)? = null,
) = ConnectedButtons(choices, { it == selected }, { if (it != selected) onSelect(it) }, modifier, enabled, Role.RadioButton, describe)

/** Any number of a few: the connected buttons of [ChoiceGroup], each on or off by itself. */
@Composable
fun <T> MultiChoiceGroup(
    choices: List<Pair<T, String>>, selected: Set<T>, onChange: (Set<T>) -> Unit, modifier: Modifier = Modifier, describe: ((T) -> String)? = null,
) = ConnectedButtons(choices, { it in selected }, { onChange(if (it in selected) selected - it else selected + it) }, modifier, true, Role.Checkbox, describe)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> ConnectedButtons(
    choices: List<Pair<T, String>>, isChosen: (T) -> Boolean, onClick: (T) -> Unit, modifier: Modifier, enabled: Boolean, buttonRole: Role,
    describe: ((T) -> String)?,
) {
    var starts by remember(choices.size) { mutableStateOf(listOf(0)) }
    Layout(modifier = modifier.selectableGroup(), content = {
        choices.forEachIndexed { i, (value, label) ->
            key(value) {
                val chosen = isChosen(value)
                val first = i in starts
                val last = i == choices.lastIndex || i + 1 in starts
                TonalToggleButton(
                    checked = chosen, onCheckedChange = { onClick(value) }, enabled = enabled,
                    shapes = when {
                        first && last -> ToggleButtonDefaults.shapes()
                        first -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        last -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 40.dp).then(
                        // A choice is announced as one of a group ("selected"), not as a switch.
                        if (buttonRole == Role.RadioButton) Modifier.clearAndSetSemantics {
                            role = buttonRole
                            this.selected = chosen
                            text = AnnotatedString(label)
                            describe?.let { contentDescription = it(value) }
                            if (enabled) onClick { onClick(value); true } else disabled()
                        } else Modifier.semantics {
                            role = buttonRole
                            describe?.let { contentDescription = it(value) }
                        }),
                ) { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }) { measurables, constraints ->
        val gap = ButtonGroupDefaults.ConnectedSpaceBetween.roundToPx()
        val available = constraints.maxWidth
        val widths = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(available) }
        val lines = lineStarts(widths, available, gap)
        if (lines != starts) starts = lines
        val rows = lines.mapIndexed { line, from ->
            val until = lines.getOrElse(line + 1) { widths.size }
            // A wrapped line is stretched to the full width; the last one stays as wide as its buttons need.
            val spare = if (line < lines.lastIndex) available - widths.subList(from, until).sum() - gap * (until - from - 1) else 0
            (from until until).map { i ->
                val extra = spare / (until - from) + if (i - from < spare % (until - from)) 1 else 0
                measurables[i].measure(Constraints.fixedWidth(widths[i] + extra))
            }
        }
        val heights = rows.map { row -> row.maxOf { it.height } }
        val width = rows.maxOfOrNull { row -> row.sumOf { it.width } + gap * (row.size - 1) } ?: 0
        layout(width.coerceIn(constraints.minWidth, available), heights.sum() + gap * (heights.size - 1).coerceAtLeast(0)) {
            var y = 0
            rows.forEachIndexed { r, row ->
                var x = 0
                row.forEach { it.placeRelative(x, y); x += it.width + gap }
                y += heights[r] + gap
            }
        }
    }
}

/** A small on/off button for an option of the thing next to it: [icon] while off, a check mark while on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OptionToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, icon: ImageVector, modifier: Modifier = Modifier, description: String? = null) {
    ToggleButton(checked, onChange, modifier.heightIn(min = 40.dp).semantics { if (description != null) contentDescription = description },
        contentPadding = PaddingValues(start = 12.dp, end = 14.dp, top = 6.dp, bottom = 6.dp)) {
        Icon(if (checked) Icons.Rounded.Check else icon, null, Modifier.size(18.dp))
        androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
