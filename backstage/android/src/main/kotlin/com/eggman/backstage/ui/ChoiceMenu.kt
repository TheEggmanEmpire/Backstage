package com.eggman.backstage.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.ui.components.BackstageMenu
import com.eggman.backstage.ui.components.MenuEntry

internal data class Choice<T>(val value: T, val label: String, val detail: String)

/** A button "[title]: chosen one" that opens a menu with all [choices]; [more] is a last entry that leads elsewhere. */
@Composable
internal fun <T> ChoiceMenu(
    title: String, choices: List<Choice<T>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
    more: Pair<String, () -> Unit>? = null,
) {
    var open by remember { mutableStateOf(false) }
    val chosen = choices.firstOrNull { it.value == selected } ?: return
    Box(modifier) {
        FilledTonalButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 40.dp), contentPadding = PaddingValues(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)) {
            Text("$title: ${chosen.label}", Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        BackstageMenu(open, { open = false }, listOfNotNull(
            choices.map { choice -> MenuEntry(choice.label, detail = choice.detail.ifEmpty { null }, selected = choice.value == selected) { onSelect(choice.value) } },
            more?.let { (label, action) -> listOf(MenuEntry(label, onClick = action)) },
        ))
    }
}
