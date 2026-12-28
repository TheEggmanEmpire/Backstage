package com.eggman.backstage.ui.hidden

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.hidden
import com.eggman.backstage.ui.AgentScreenActivity
import com.eggman.backstage.ui.Choice
import com.eggman.backstage.ui.ChoiceMenu
import com.eggman.backstage.ui.settings.SettingsGroup
import com.eggman.backstage.ui.settings.SettingsStores
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One screen as the pane lists it. */
internal data class HiddenScreenCard(val owner: String, val app: String?, val width: Int, val height: Int, val screen: HiddenScreen? = null,
    val agentWorking: Boolean = false, val packageName: String? = null) {
    val title: String get() = (if (HiddenScreenHost.isUsers(owner) && !agentWorking) "" else "Agent · ") + (app ?: "no app open")
}

internal object HiddenScreensPaneRules {
    /** Subagents show their screens in their own card. */
    fun listed(owner: String): Boolean = owner == HiddenScreenHost.MAIN_OWNER || HiddenScreenHost.isUsers(owner)
    fun visible(hiddenChosen: Boolean, cards: List<HiddenScreenCard>): Boolean = hiddenChosen || cards.isNotEmpty()
    /** Whether [roomDp] of height leaves space for live pictures above the conversation; never while the user types. */
    fun pictures(roomDp: Int, typing: Boolean): Boolean = !typing && roomDp >= 560
    /** Whether the pane fits next to the desktop's: with little height the input row and Stop need the space. */
    fun besideDesktop(roomDp: Int, typing: Boolean): Boolean = !typing && roomDp >= 700
    fun canAdd(open: Int, problem: String?): Boolean = problem == null && open < HiddenScreenHost.MAX_SCREENS
}

/**
 * The per-app screens at the top of the chat: live and touchable, with pop-out, full screen and "open another".
 * [collapsed] leaves only the title row, so the conversation gets the space.
 */
@Composable
internal fun HiddenScreensPane(
    hiddenChosen: Boolean, collapsed: Boolean, onCollapse: (Boolean) -> Unit, modifier: Modifier = Modifier,
) {
    val host = DesktopHosts.hidden() ?: return
    var cards by remember { mutableStateOf(emptyList<HiddenScreenCard>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var desktopShown by remember { mutableStateOf(false) }
    val opening by AppScreens.opening.collectAsState()
    val popped by HiddenScreenPopups.shown.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(host) {
        while (true) {
            cards = withContext(Dispatchers.IO) { AppScreens.cards() }
            problem = withContext(Dispatchers.IO) { AppScreens.problem() }
            desktopShown = withContext(Dispatchers.IO) {
                runCatching { DesktopHosts.current?.let { it.geometry() != null && !it.externalDesktop() } }.getOrNull() == true
            }
            delay(1_000)
        }
    }
    if (!HiddenScreensPaneRules.visible(hiddenChosen, cards)) return
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp().value.toInt() }
    val room = LocalConfiguration.current.screenHeightDp - keyboard
    if (!hiddenChosen && !HiddenScreensPaneRules.besideDesktop(room, typing = keyboard > 0)) return
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (cards.isEmpty()) "Per-app screens" else "Per-app screens · ${cards.size}", Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge)
            IconButton(onClick = { AppScreens.pick(context) }, enabled = opening.app == null && HiddenScreensPaneRules.canAdd(host.hiddenScreens().size, problem)) {
                Icon(Icons.Default.Add, "Open an app on a new per-app screen")
            }
            IconButton(onClick = { onCollapse(!collapsed) }) {
                Icon(if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    if (collapsed) "Show the per-app screens" else "Hide the per-app screens")
            }
        }
        val line = opening.app?.let { "Opening $it…" } ?: opening.failure
            ?: (problem ?: "The agent's screen shows here while it works. Tap + to open one yourself.".takeIf { cards.isEmpty() }).takeUnless { collapsed }
        line?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                color = if (it == opening.failure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (collapsed) return@Column
        if (hiddenChosen && keyboard == 0) AppScreenSizeMenu()
        // The conversation, questions and the input row come first: with little room left (keyboard, landscape, split
        // screen) only the titles and buttons stay.
        // The chat shows one live area at a time: next to the desktop only the titles and buttons stay.
        val pictures = HiddenScreensPaneRules.pictures(room, typing = keyboard > 0) && (hiddenChosen || !desktopShown)
        val height = (room / 3).coerceIn(160, 320).dp
        if (cards.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            cards.forEach { card ->
                key(card.screen ?: card.owner) {
                    // A landscape screen is as wide as the pane at most; its picture stays whole inside.
                    val widest = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp - 48).coerceIn(148, 560).dp
                    val width = (height * (card.width.toFloat() / card.height.coerceAtLeast(1))).coerceIn(148.dp, widest)
                    Column(Modifier.width(width)) {
                        if (pictures) Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                            if (card.owner in popped) TextButton(onClick = { HiddenScreenPopups.hide(card.owner) }) { Text("Popped out. Show here") }
                            else AndroidView(factory = { HiddenScreenView(it, card.owner, card.screen) }, modifier = Modifier.fillMaxSize())
                        }
                        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            card.packageName?.let { AppIcon(it, 20.dp) }
                            Text(card.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Row {
                            val small = Modifier.size(36.dp)
                            IconButton(onClick = { HiddenScreenPopups.show(context, card.owner, card.screen) }, small) { Icon(Icons.Default.PictureInPictureAlt, "Pop out") }
                            IconButton(onClick = { AppScreenActivity.showFullScreen(context, card.owner) }, small) { Icon(Icons.Default.Fullscreen, "Full screen") }
                            IconButton(onClick = { card.screen?.let(AppScreens::close) }, small) {
                                Icon(Icons.Default.Close, if (card.agentWorking) "Stop the agent and close its screen"
                                    else "Close the app and its screen")
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The size of the next per-app screen; open ones keep theirs. */
@Composable
private fun AppScreenSizeMenu() {
    val context = LocalContext.current
    val settings = remember(context) { SettingsStores.get(context) }
    var size by remember { mutableStateOf(settings.appScreenSize) }
    val sizes by produceState(emptyList<AppScreens.SizeChoice>(), LocalConfiguration.current) {
        value = withContext(Dispatchers.IO) { AppScreens.sizes(context) }
    }
    ChoiceMenu("Size of new screens", sizes.map { Choice(it.size, it.size.label, it.detail) }, size, onSelect = { size = it; settings.appScreenSize = it },
        more = "Custom and pop-out size" to {
            context.startActivity(android.content.Intent(context, AgentScreenActivity::class.java).putExtra(EntryRouter.EXTRA_TRUST, EntryRouter.trustToken)
                .putExtra(EntryRouter.EXTRA_SCREEN, "settings").putExtra(EntryRouter.EXTRA_SETTINGS_GROUP, SettingsGroup.DESKTOP.name))
        })
}
