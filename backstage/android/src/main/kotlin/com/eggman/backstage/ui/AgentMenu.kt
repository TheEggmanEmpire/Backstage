package com.eggman.backstage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DrawerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.eggman.backstage.R
import com.eggman.backstage.entry.EntryRouter.Screen
import com.eggman.backstage.shell.ShellPage

/** An entry of the menu: one of the app's Flutter pages, or one of the agent's own. */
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
                    entry(MenuTarget.Agent(Screen.CHAT), stringResource(R.string.bs_nav_home)) { Icon(Icons.Outlined.Home, null) }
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
