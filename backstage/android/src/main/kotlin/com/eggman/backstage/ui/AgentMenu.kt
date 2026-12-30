package com.eggman.backstage.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardAlt
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.eggman.backstage.R
import com.eggman.backstage.entry.EntryRouter.Screen
import com.eggman.backstage.shell.ShellMenu
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.settings.SettingsCatalog
import com.eggman.backstage.ui.settings.SettingsGroup
import com.eggman.backstage.ui.settings.availableCompanionSettings
import com.eggman.backstage.update.AppUpdates
import kotlinx.coroutines.launch

/** An entry of the menu: one of the app's Flutter pages, or one of the agent's own. */
internal sealed interface MenuTarget {
    /** [section]: the category of Dextop's settings, with [ShellPage.SETTINGS]. */
    data class Page(val page: ShellPage, val section: String? = null) : MenuTarget
    /** [group]: the settings page, with [Screen.SETTINGS]. */
    data class Agent(val screen: Screen, val group: SettingsGroup? = null) : MenuTarget

    /** The [ShellMenu] key of the block this entry is in, or null for the main pages. */
    val block: String? get() = when {
        this is Agent && screen == Screen.SETTINGS -> ShellMenu.KEY_BACKSTAGE_OPEN
        this is Page && page != ShellPage.LINUX -> ShellMenu.KEY_DEXTOP_OPEN
        else -> null
    }

    companion object {
        /** The entry that stands for an agent page; null for a page the menu does not hold. */
        fun of(screen: Screen, group: SettingsGroup): MenuTarget? = when (screen) {
            Screen.CHAT, Screen.HISTORY, Screen.SCHEDULES -> Agent(screen)
            Screen.SETTINGS -> Agent(screen, group)
            Screen.SKILLS -> Agent(Screen.SETTINGS, SettingsGroup.INSTRUCTIONS)
            Screen.LICENSES -> Page(ShellPage.SETTINGS, "about")
            Screen.DESKTOP, Screen.SETUP -> null
        }
    }
}

internal val SettingsGroup.icon: ImageVector get() = when (this) {
    SettingsGroup.MODEL -> Icons.Outlined.Cloud
    SettingsGroup.INSTRUCTIONS -> Icons.Outlined.EditNote
    SettingsGroup.AGENT -> Icons.Outlined.AutoAwesome
    SettingsGroup.SAFETY -> Icons.Outlined.Shield
    SettingsGroup.SCREEN -> Icons.Outlined.Visibility
    SettingsGroup.ACCESSIBILITY -> Icons.Outlined.AccessibilityNew
    SettingsGroup.VOICE -> Icons.Outlined.MicNone
    SettingsGroup.LINUX -> Icons.Outlined.Folder
    SettingsGroup.COMPUTERS -> Icons.Outlined.Dns
    SettingsGroup.BUBBLE -> Icons.Outlined.ChatBubbleOutline
    SettingsGroup.CONNECTIONS -> Icons.Outlined.Hub
    SettingsGroup.AUTOMATION -> Icons.Outlined.Bolt
    SettingsGroup.OMP -> Icons.Outlined.Terminal
    SettingsGroup.DESKTOP -> Icons.Outlined.PictureInPictureAlt
    SettingsGroup.UPDATES -> Icons.Outlined.SystemUpdateAlt
    SettingsGroup.ABOUT -> Icons.Outlined.SettingsBackupRestore
}

private fun dextopIcon(id: String): ImageVector = when (id) {
    "display" -> Icons.Outlined.DisplaySettings
    "auto" -> Icons.Outlined.DirectionsCar
    "mouse" -> Icons.Outlined.Mouse
    "keyboard" -> Icons.Outlined.KeyboardAlt
    "apps" -> Icons.Outlined.Apps
    "interaction" -> Icons.Outlined.Gesture
    "status" -> Icons.Outlined.MonitorHeart
    "device" -> Icons.Outlined.Devices
    "about" -> Icons.Outlined.Info
    else -> Icons.Outlined.Tune
}

/** What the menu keeps for both sides of the app ([ShellMenu]), as Compose state that follows writes of either side. */
@Stable
internal class MenuState(private val context: Context) {
    private var version by mutableIntStateOf(0)
    fun isOpen(key: String): Boolean = version.let { ShellMenu.isOpen(context, key) }
    fun setOpen(key: String, open: Boolean) { ShellMenu.setOpen(context, key, open); refresh() }
    fun toggle(key: String) = setOpen(key, !isOpen(key))
    fun refresh() { version++ }
}

@Composable
internal fun rememberMenuState(): MenuState {
    val context = LocalContext.current.applicationContext
    val state = remember(context) { ShellMenu.load(context); MenuState(context) }
    DisposableEffect(state) {
        // SharedPreferences holds its listeners weakly: onDispose keeps this one alive.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> state.refresh() }
        val preferences = ShellMenu.state(context)
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleResumeEffect(state) { state.refresh(); onPauseOrDispose {} }
    return state
}

/**
 * The menu around every agent page, drawn like the one of the Flutter pages: from [ShellMenu.PANE_MIN_WIDTH] on a pane
 * beside the page that stays as the user left it, below that a drawer over the page. Only its button opens the drawer: a
 * swipe from the edge belongs to the live desktop. [content] gets the button to show in its title row, or null while the
 * pane has it. With no [current] entry and [enabled] false (setup) there is only the page.
 */
@Composable
internal fun AgentMenu(
    current: MenuTarget?, onSelect: (MenuTarget) -> Unit, enabled: Boolean = true, state: MenuState = rememberMenuState(),
    drawer: DrawerState = rememberDrawerState(DrawerValue.Closed), content: @Composable (menu: (@Composable () -> Unit)?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val wide = LocalConfiguration.current.screenWidthDp >= ShellMenu.PANE_MIN_WIDTH
    val pane = enabled && wide && state.isOpen(ShellMenu.KEY_PANE_OPEN)
    LaunchedEffect(wide) { if (wide && drawer.isOpen) drawer.snapTo(DrawerValue.Closed) }
    // A page shows where it belongs: its block unfolds when the page opens. The user may fold it afterwards.
    LaunchedEffect(current) { current?.block?.let { state.setOpen(it, true) } }
    val toggle: () -> Unit = {
        if (wide) state.toggle(ShellMenu.KEY_PANE_OPEN) else scope.launch { if (drawer.isOpen) drawer.close() else drawer.open() }
    }
    val button: @Composable () -> Unit = { ActionButton(Icons.Rounded.Menu, "Menu", toggle) }
    val close: @Composable () -> Unit = { ActionButton(Icons.Rounded.Menu, "Close menu", toggle) }
    ModalNavigationDrawer(
        drawerContent = {
            if (!wide && enabled) ModalDrawerSheet(drawer, Modifier.width(ShellMenu.PANE_WIDTH.dp), drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                windowInsets = WindowInsets(0, 0, 0, 0)) {
                MenuContent(current, state, close) { scope.launch { drawer.close() }; onSelect(it) }
            }
        },
        drawerState = drawer, gesturesEnabled = drawer.isOpen,
    ) {
        // The page keeps its place in the tree in every case, and the pane comes and goes at once: the live desktop is
        // resized one time instead of on every frame of an animation.
        Row(Modifier.fillMaxSize()) {
            if (pane) Surface(Modifier.width(ShellMenu.PANE_WIDTH.dp).fillMaxHeight(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                MenuContent(current, state, button, onSelect)
            }
            Box(Modifier.weight(1f).fillMaxHeight().then(
                if (pane) Modifier.consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)) else Modifier)) {
                content(if (pane || !enabled) null else button)
            }
        }
    }
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
}

@Composable
private fun MenuContent(current: MenuTarget?, state: MenuState, button: @Composable () -> Unit, onSelect: (MenuTarget) -> Unit) {
    val context = LocalContext.current
    val dextop by ShellMenu.dextop.collectAsState()
    val updates = remember(context) { AppUpdates.available(context) }
    val update by updates.collectAsState(false)
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { resumed++; onPauseOrDispose {} }
    val companion = availableCompanionSettings()
    val groups = remember(context, companion, resumed) { SettingsCatalog.groups(context).mapNotNull { SettingsGroup.parse(it["id"]) } }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))) {
        Row(Modifier.fillMaxWidth().heightIn(min = HEADER_HEIGHT).padding(start = 28.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Backstage", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            button()
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 16.dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
            @Composable fun entry(target: MenuTarget, label: String, icon: ImageVector, nested: Boolean = false, badge: Boolean = false) =
                MenuItem(label, icon, target == current, nested, badge) { onSelect(target) }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                entry(MenuTarget.Agent(Screen.CHAT), stringResource(R.string.bs_nav_home), Icons.Outlined.Home)
                entry(MenuTarget.Agent(Screen.HISTORY), "Task history", Icons.Rounded.History)
                entry(MenuTarget.Agent(Screen.SCHEDULES), "Automate", Icons.Outlined.Schedule)
                entry(MenuTarget.Page(ShellPage.LINUX), stringResource(R.string.bs_nav_linux), ImageVector.vectorResource(R.drawable.bs_nav_penguin))
            }
            Spacer(Modifier.height(12.dp))
            MenuBlock("Backstage settings", Icons.Outlined.Tune, state, ShellMenu.KEY_BACKSTAGE_OPEN, update) {
                groups.forEach { group ->
                    entry(MenuTarget.Agent(Screen.SETTINGS, group), group.title, group.icon, nested = true, badge = group == SettingsGroup.UPDATES && update)
                }
            }
            Spacer(Modifier.height(8.dp))
            MenuBlock("Dextop settings", Icons.Outlined.DesktopWindows, state, ShellMenu.KEY_DEXTOP_OPEN) {
                entry(MenuTarget.Page(ShellPage.DESKTOP), "Desktop options", Icons.Outlined.SpaceDashboard, nested = true)
                dextop.forEach { entry(MenuTarget.Page(ShellPage.SETTINGS, it.id), it.title, dextopIcon(it.id), nested = true) }
            }
        }
    }
}

@Composable
private fun MenuItem(label: String, icon: ImageVector, selected: Boolean, nested: Boolean, badge: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(selected) { if (selected) view.bringIntoView() }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 44.dp) {
    Surface(selected, onClick, Modifier.fillMaxWidth().bringIntoViewRequester(view), shape = CircleShape,
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface) {
        Row(Modifier.heightIn(min = if (nested) 44.dp else 48.dp).padding(start = if (nested) 24.dp else 16.dp, end = if (nested) 12.dp else 16.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            DottedIcon(icon, badge, if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.W700 else FontWeight.W500,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
    }
}

/** A menu icon, with a dot while an update is available. */
@Composable
private fun DottedIcon(icon: ImageVector, dot: Boolean, tint: Color) = BadgedBox({
    if (dot) Badge(Modifier.semantics { contentDescription = "Update available" })
}) { Icon(icon, null, Modifier.size(20.dp), tint = tint) }

/** A cluster of settings pages on one tonal container. Its header only folds and unfolds it. */
@Composable
private fun MenuBlock(title: String, icon: ImageVector, state: MenuState, key: String, badge: Boolean = false, children: @Composable () -> Unit) {
    val open = state.isOpen(key)
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(FOLD_MS), label = "chevron")
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerHigh, contentColor = colors.onSurface) {
        Column(Modifier.padding(4.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(CircleShape)
                    .clickable(onClickLabel = if (open) "Collapse" else "Expand", role = Role.Button) { state.toggle(key) }
                    .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                DottedIcon(icon, badge && !open, colors.primary)
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.W700, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp).rotate(turn), tint = colors.onSurfaceVariant)
            }
            AnimatedVisibility(open, enter = expandVertically(tween(FOLD_MS, easing = EaseOutCubic)) + fadeIn(tween(FOLD_MS)),
                exit = shrinkVertically(tween(FOLD_MS, easing = EaseOutCubic)) + fadeOut(tween(FOLD_MS))) { Column { children() } }
        }
    }
}

private const val FOLD_MS = 200
