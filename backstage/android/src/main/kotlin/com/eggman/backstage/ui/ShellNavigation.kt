package com.eggman.backstage.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eggman.backstage.R
import com.eggman.backstage.entry.EntryRouter.Screen
import com.eggman.backstage.shell.ShellPage

private data class AiTab(val screen: Screen, val label: String)
private val aiTabs = listOf(AiTab(Screen.CHAT, "Chat"), AiTab(Screen.HISTORY, "History"),
    AiTab(Screen.SCHEDULES, "Automate"), AiTab(Screen.SETTINGS, "Agent settings"))

/** The Agent destination's own pages, as a connected button group: the selected segment is a full pill. */
@Composable
internal fun AiTabs(screen: Screen, onSelect: (Screen) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).height(IntrinsicSize.Min).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        aiTabs.forEachIndexed { index, tab ->
            val selected = screen == tab.screen
            val start = if (selected || index == 0) 24.dp else 8.dp
            val end = if (selected || index == aiTabs.lastIndex) 24.dp else 8.dp
            val shape = RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
            Box(
                // The longest label gets the room to stay on one line on a phone.
                Modifier.weight(if (tab.label.length > 10) 1.35f else 1f).fillMaxHeight().heightIn(min = 48.dp).clip(shape)
                    .background(if (selected) colors.secondary else colors.secondaryContainer)
                    .selectable(selected, role = Role.Tab) { onSelect(tab.screen) }
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(tab.label, color = if (selected) colors.onSecondary else colors.onSecondaryContainer,
                    style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * The shell's bottom bar or, in a wide window, its rail, with the same destinations, glyphs and measurements as the one
 * on the Flutter pages, so nothing moves when changing between them. Agent stays selected.
 */
@Composable
internal fun ShellNavigation(wide: Boolean, windowWidthDp: Int, onSelect: (ShellPage) -> Unit) {
    val labels = listOf(stringResource(R.string.bs_nav_home), "Agent", stringResource(R.string.bs_nav_linux),
        stringResource(R.string.bs_nav_settings))
    val pages = listOf(ShellPage.HOME, null, ShellPage.LINUX, ShellPage.SETTINGS)
    val select: (Int) -> Unit = { index -> pages[index]?.let(onSelect) }
    if (wide) ShellRail(labels, extended = windowWidthDp >= 1200, select) else ShellBar(labels, inline = windowWidthDp >= 600, select)
}

@Composable
private fun ShellBar(labels: List<String>, inline: Boolean, select: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .height(IntrinsicSize.Min).heightIn(min = 80.dp).selectableGroup(),
        horizontalArrangement = if (inline) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally) else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            val pressed = remember { MutableInteractionSource() }
            val cell = Modifier.destination(index, pressed, select).fillMaxHeight()
            if (inline) Box(cell.widthIn(min = 104.dp), contentAlignment = Alignment.Center) {
                Row(Modifier.pill(index, pressed).heightIn(min = 40.dp).widthIn(min = 104.dp).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    ShellIcon(index)
                    ShellLabel(index, label)
                }
            } else Column(cell.weight(1f).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                IconPill(index, pressed)
                ShellLabel(index, label)
            }
        }
    }
}

@Composable
private fun ShellRail(labels: List<String>, extended: Boolean, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxHeight()) {
        Column(
            Modifier.fillMaxHeight().background(colors.surfaceContainerLow)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                .width(if (extended) 184.dp else 76.dp).verticalScroll(rememberScrollState()).selectableGroup(),
        ) {
            Box(Modifier.width(if (extended) 184.dp else 76.dp).padding(vertical = 24.dp), contentAlignment = Alignment.Center) { AppIcon() }
            labels.forEachIndexed { index, label ->
                val pressed = remember { MutableInteractionSource() }
                val cell = Modifier.fillMaxWidth().destination(index, pressed, select)
                if (extended) Row(cell.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(76.dp), contentAlignment = Alignment.Center) { IconPill(index, pressed) }
                    ShellLabel(index, label)
                } else Column(cell.padding(start = 8.dp, end = 8.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconPill(index, pressed)
                    ShellLabel(index, label)
                }
            }
        }
        VerticalDivider()
    }
}

private const val AGENT = 1

/** The whole cell reacts to a tap; only its pill shows the ripple. */
private fun Modifier.destination(index: Int, pressed: MutableInteractionSource, select: (Int) -> Unit) =
    selectable(index == AGENT, pressed, indication = null, role = Role.Tab) { select(index) }

@Composable
private fun Modifier.pill(index: Int, pressed: MutableInteractionSource): Modifier = clip(CircleShape)
    .then(if (index == AGENT) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
    .indication(pressed, ripple())

@Composable
private fun IconPill(index: Int, pressed: MutableInteractionSource) {
    Box(Modifier.size(56.dp, 32.dp).pill(index, pressed), contentAlignment = Alignment.Center) { ShellIcon(index) }
}

@Composable
private fun ShellLabel(index: Int, label: String) {
    Text(label, style = MaterialTheme.typography.labelMedium,
        fontWeight = if (index == AGENT) FontWeight.Bold else FontWeight.Medium,
        color = if (index == AGENT) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = if (LocalDensity.current.fontScale > 1f) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
}

/** The launcher icon's two layers, cropped like an adaptive icon (the visible part is two thirds of a layer). */
@Composable
private fun AppIcon() {
    Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
        for (layer in listOf(R.drawable.bs_ic_launcher_bg, R.drawable.bs_ic_launcher_fg))
            Image(painterResource(layer), null, Modifier.requiredSize(51.dp))
    }
}

@Composable
private fun ShellIcon(index: Int) {
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides if (index == AGENT) colors.onSecondaryContainer else colors.onSurfaceVariant) {
        when (index) {
            0 -> Icon(Icons.Outlined.Home, null)
            AGENT -> Icon(Icons.Filled.AutoAwesome, null)
            2 -> Icon(painterResource(R.drawable.bs_nav_penguin), null)
            else -> Icon(Icons.Outlined.Tune, null)
        }
    }
}
