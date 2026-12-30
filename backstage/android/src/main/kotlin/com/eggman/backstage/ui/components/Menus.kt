package com.eggman.backstage.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** An entry of a [BackstageMenu]. [selected] is null for an action and tells for a choice whether it is the current one. */
class MenuEntry(
    val label: String, val icon: ImageVector? = null, val detail: String? = null, val selected: Boolean? = null,
    val destructive: Boolean = false, val enabled: Boolean = true, val onClick: () -> Unit,
)

/** Every dropdown menu of the app: rounded groups of rounded entries, the current choice marked with a check. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BackstageMenu(expanded: Boolean, onDismiss: () -> Unit, groups: List<List<MenuEntry>>) {
    val shown = groups.filter { it.isNotEmpty() }
    DropdownMenuPopup(expanded, onDismiss) {
        Column(Modifier.widthIn(max = 340.dp).heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.7f).dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing)) {
            shown.forEachIndexed { g, entries ->
                DropdownMenuGroup(MenuDefaults.groupShape(g, shown.size)) {
                    entries.forEachIndexed { i, entry -> Entry(entry, i, entries.size, onDismiss) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Entry(entry: MenuEntry, index: Int, count: Int, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (entry.destructive) colors.error else androidx.compose.ui.graphics.Color.Unspecified
    val text: @Composable () -> Unit = { Text(entry.label, color = tint, maxLines = 3, overflow = TextOverflow.Ellipsis) }
    val supporting: (@Composable () -> Unit)? = entry.detail?.takeIf { it.isNotEmpty() }?.let { { Text(it) } }
    val leading: (@Composable () -> Unit)? = entry.icon?.let { { Icon(it, null, Modifier.size(MenuDefaults.LeadingIconSize), tint = if (entry.destructive) colors.error else androidx.compose.material3.LocalContentColor.current) } }
    if (entry.selected == null) DropdownMenuItem(onClick = { onDismiss(); entry.onClick() }, text = text, shape = MenuDefaults.itemShape(index, count).shape,
        leadingIcon = leading, enabled = entry.enabled, supportingText = supporting)
    else DropdownMenuItem(selected = entry.selected, onClick = { onDismiss(); entry.onClick() }, text = text, shapes = MenuDefaults.itemShape(index, count),
        leadingIcon = leading, enabled = entry.enabled, supportingText = supporting,
        colors = MenuDefaults.selectableItemColors().copy(
            selectedContainerColor = colors.secondaryContainer, selectedTextColor = colors.onSecondaryContainer,
            selectedLeadingIconColor = colors.onSecondaryContainer, selectedTrailingIconColor = colors.onSecondaryContainer),
        trailingIcon = if (entry.selected) { { Icon(Icons.Rounded.Check, "Selected", Modifier.size(MenuDefaults.TrailingIconSize)) } } else null)
}

/** The button for everything that is not a main action. */
@Composable
fun MoreButton(description: String, groups: List<List<MenuEntry>>, modifier: Modifier = Modifier) {
    if (groups.all { it.isEmpty() }) return
    var open by remember { mutableStateOf(false) }
    Box {
        ActionButton(Icons.Rounded.MoreVert, description, { open = true }, modifier)
        BackstageMenu(open, { open = false }, groups)
    }
}

/** A main action with a menu of its variants: the button does it at once, the arrow ([menuDescription]) shows the rest. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SplitActionButton(
    label: String, icon: ImageVector, onClick: () -> Unit, menuDescription: String, entries: List<MenuEntry>, modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    SplitButtonLayout(
        leadingButton = {
            SplitButtonDefaults.LeadingButton(onClick, enabled = enabled) {
                Icon(icon, null, Modifier.size(SplitButtonDefaults.LeadingIconSize))
                androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        trailingButton = {
            Box {
                SplitButtonDefaults.TrailingButton(open, { open = it }, enabled = enabled, modifier = Modifier.semantics {
                    contentDescription = menuDescription
                    stateDescription = if (open) "Expanded" else "Collapsed"
                }) { Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(SplitButtonDefaults.TrailingIconSize)) }
                BackstageMenu(open, { open = false }, listOf(entries))
            }
        },
        modifier = modifier,
    )
}
