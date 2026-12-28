package com.eggman.backstage.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow

internal data class Choice<T>(val value: T, val label: String, val detail: String)

/** A chip "[title]: chosen one" that opens a menu with all [choices]; [more] is a last entry that leads elsewhere. */
@Composable
internal fun <T> ChoiceMenu(
    title: String, choices: List<Choice<T>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier,
    more: Pair<String, () -> Unit>? = null,
) {
    var open by remember { mutableStateOf(false) }
    val chosen = choices.firstOrNull { it.value == selected } ?: return
    Box(modifier) {
        AssistChip(onClick = { open = true }, label = { Text("$title: ${chosen.label}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { Icon(Icons.Default.ArrowDropDown, null) })
        DropdownMenu(open, { open = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(onClick = { open = false; onSelect(choice.value) },
                    text = {
                        Column {
                            Text(choice.label)
                            if (choice.detail.isNotEmpty()) Text(choice.detail, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingIcon = if (choice.value == selected) { { Icon(Icons.Default.Check, "Selected") } } else null)
            }
            more?.let { (label, action) ->
                HorizontalDivider()
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
            }
        }
    }
}
