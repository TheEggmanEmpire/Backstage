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
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DrawerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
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

/** An entry of the menu: one of the app's pages, or one of the Agent destination's own. */
internal sealed interface MenuTarget {
    data class Page(val page: ShellPage) : MenuTarget
    data class Agent(val screen: Screen) : MenuTarget
}

@Composable
internal fun AgentMenuButton(onClick: () -> Unit) = IconButton(onClick) { Icon(Icons.Outlined.Menu, "Menu") }

/** The menu behind [AgentMenuButton]. Only the button opens it: a swipe from the edge belongs to the live desktop. */
@Composable
internal fun AgentMenu(state: DrawerState, screen: Screen, onSelect: (MenuTarget) -> Unit, content: @Composable () -> Unit) {
    val current = if (screen == Screen.SETTINGS) MenuTarget.Page(ShellPage.SETTINGS) else MenuTarget.Agent(screen)
    ModalNavigationDrawer(
        drawerContent = {
            ModalDrawerSheet(state, Modifier.width(280.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Backstage", Modifier.padding(start = 28.dp, top = 24.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge)
                    @Composable fun entry(target: MenuTarget, label: String, icon: @Composable () -> Unit) =
                        NavigationDrawerItem({ Text(label) }, selected = target == current, onClick = { onSelect(target) },
                            modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding), icon = icon)
                    entry(MenuTarget.Page(ShellPage.HOME), stringResource(R.string.bs_nav_home)) { Icon(Icons.Outlined.Home, null) }
                    entry(MenuTarget.Agent(Screen.CHAT), "Agent") { Icon(Icons.Outlined.AutoAwesome, null) }
                    entry(MenuTarget.Agent(Screen.HISTORY), "Task history") { Icon(Icons.Outlined.History, null) }
                    entry(MenuTarget.Agent(Screen.SCHEDULES), "Automate") { Icon(Icons.Outlined.Schedule, null) }
                    entry(MenuTarget.Page(ShellPage.LINUX), stringResource(R.string.bs_nav_linux)) { Icon(painterResource(R.drawable.bs_nav_penguin), null) }
                    entry(MenuTarget.Page(ShellPage.SETTINGS), stringResource(R.string.bs_nav_settings)) { Icon(Icons.Outlined.Tune, null) }
                }
            }
        },
        drawerState = state, gesturesEnabled = state.isOpen, content = content,
    )
}

/**
 * The shell's bottom bar or, in a wide window, its rail, with the same destinations, glyphs and measurements as the one
 * on the Flutter pages, so nothing moves when changing between them. [page] is the selected one; null is Agent.
 */
@Composable
internal fun ShellNavigation(wide: Boolean, windowWidthDp: Int, page: ShellPage?, onSelect: (ShellPage?) -> Unit) {
    val labels = listOf(stringResource(R.string.bs_nav_home), "Agent", stringResource(R.string.bs_nav_linux),
        stringResource(R.string.bs_nav_settings))
    val pages = listOf(ShellPage.HOME, null, ShellPage.LINUX, ShellPage.SETTINGS)
    val selected = pages.indexOf(page)
    val select: (Int) -> Unit = { index -> onSelect(pages[index]) }
    if (wide) ShellRail(labels, selected, extended = windowWidthDp >= 1200, select)
    else ShellBar(labels, selected, inline = windowWidthDp >= 600, select)
}

@Composable
private fun ShellBar(labels: List<String>, selected: Int, inline: Boolean, select: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .height(IntrinsicSize.Min).heightIn(min = 80.dp).selectableGroup(),
        horizontalArrangement = if (inline) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally) else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            val pressed = remember { MutableInteractionSource() }
            val cell = Modifier.destination(index == selected, pressed) { select(index) }.fillMaxHeight()
            if (inline) Box(cell.widthIn(min = 104.dp), contentAlignment = Alignment.Center) {
                Row(Modifier.pill(index == selected, pressed).heightIn(min = 40.dp).widthIn(min = 104.dp).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    ShellIcon(index, index == selected)
                    ShellLabel(index == selected, label)
                }
            } else Column(cell.weight(1f).padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                IconPill(index, index == selected, pressed)
                ShellLabel(index == selected, label)
            }
        }
    }
}

@Composable
private fun ShellRail(labels: List<String>, selected: Int, extended: Boolean, select: (Int) -> Unit) {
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
                val cell = Modifier.fillMaxWidth().destination(index == selected, pressed) { select(index) }
                if (extended) Row(cell.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(76.dp), contentAlignment = Alignment.Center) { IconPill(index, index == selected, pressed) }
                    ShellLabel(index == selected, label)
                } else Column(cell.padding(start = 8.dp, end = 8.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconPill(index, index == selected, pressed)
                    ShellLabel(index == selected, label)
                }
            }
        }
        VerticalDivider()
    }
}

/** The whole cell reacts to a tap; only its pill shows the ripple. */
private fun Modifier.destination(selected: Boolean, pressed: MutableInteractionSource, onClick: () -> Unit) =
    selectable(selected, pressed, indication = null, role = Role.Tab, onClick = onClick)

@Composable
private fun Modifier.pill(selected: Boolean, pressed: MutableInteractionSource): Modifier = clip(CircleShape)
    .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
    .indication(pressed, ripple())

@Composable
private fun IconPill(index: Int, selected: Boolean, pressed: MutableInteractionSource) {
    Box(Modifier.size(56.dp, 32.dp).pill(selected, pressed), contentAlignment = Alignment.Center) { ShellIcon(index, selected) }
}

@Composable
private fun ShellLabel(selected: Boolean, label: String) {
    Text(label, style = MaterialTheme.typography.labelMedium,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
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

/** Only Agent and Settings have pages here, so only they need a selected form. */
@Composable
private fun ShellIcon(index: Int, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant) {
        when (index) {
            0 -> Icon(Icons.Outlined.Home, null)
            1 -> Icon(if (selected) Icons.Filled.AutoAwesome else Icons.Outlined.AutoAwesome, null)
            2 -> Icon(painterResource(R.drawable.bs_nav_penguin), null)
            else -> Icon(if (selected) Icons.Rounded.Tune else Icons.Outlined.Tune, null)
        }
    }
}
