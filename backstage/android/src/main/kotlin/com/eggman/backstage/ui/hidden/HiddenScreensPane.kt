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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import com.eggman.backstage.ui.BackstageCard
import com.eggman.backstage.ui.Choice
import com.eggman.backstage.ui.ChoiceMenu
import com.eggman.backstage.ui.chat.CollapseButton
import com.eggman.backstage.ui.chat.STAGE_BUTTON
import com.eggman.backstage.ui.chat.STAGE_PICTURE_RADIUS
import com.eggman.backstage.ui.chat.StageCard
import com.eggman.backstage.ui.chat.StageHeader
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.Emphasis
import com.eggman.backstage.ui.components.MenuEntry
import com.eggman.backstage.ui.components.MoreButton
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
    StageCard(modifier) {
        StageHeader(Icons.Outlined.Smartphone, "Per-app screens", when (cards.size) { 0 -> null; 1 -> "1 open"; else -> "${cards.size} open" }) {
            ActionButton(Icons.Rounded.Add, "Open an app on a new per-app screen", { AppScreens.pick(context) }, STAGE_BUTTON, Emphasis.TONAL,
                enabled = opening.app == null && HiddenScreensPaneRules.canAdd(host.hiddenScreens().size, problem))
            CollapseButton(collapsed, "Show the per-app screens", "Hide the per-app screens", onCollapse)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val line = opening.app?.let { "Opening $it…" } ?: opening.failure
                ?: (problem ?: "The agent's screen shows here while it works. Tap + to open one yourself.".takeIf { cards.isEmpty() }).takeUnless { collapsed }
            line?.let {
                Text(it, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    color = if (it == opening.failure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (collapsed) return@Column
            // The conversation, questions and the input row come first: with little room left (keyboard, landscape, split
            // screen) only the titles and buttons stay.
            // The chat shows one live area at a time: next to the desktop only the titles and buttons stay.
            val pictures = HiddenScreensPaneRules.pictures(room, typing = keyboard > 0) && (hiddenChosen || !desktopShown)
            if (cards.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cards.forEach { card -> key(card.screen ?: card.owner) { ScreenCard(card, (room / 4).coerceIn(160, 320), pictures, card.owner in popped) } }
            }
            if (hiddenChosen && keyboard == 0) AppScreenSizeMenu()
        }
    }
}

/** One per-app screen: its live picture, the app in it, full screen, and the rest in a menu. */
@Composable
private fun ScreenCard(card: HiddenScreenCard, heightDp: Int, picture: Boolean, popped: Boolean) {
    val context = LocalContext.current
    // A landscape screen is as wide as the pane at most; its picture stays whole inside.
    val widest = (LocalConfiguration.current.screenWidthDp - 72).coerceIn(184, 560).dp
    val width = (heightDp.dp * (card.width.toFloat() / card.height.coerceAtLeast(1))).coerceIn(184.dp, widest)
    BackstageCard(Modifier.width(width), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        if (picture) Box(Modifier.fillMaxWidth().padding(8.dp).height(heightDp.dp).clip(RoundedCornerShape(STAGE_PICTURE_RADIUS)), contentAlignment = Alignment.Center) {
            if (popped) FilledTonalButton(onClick = { HiddenScreenPopups.hide(card.owner) }) { Text("Popped out. Show here") }
            else AndroidView(factory = { HiddenScreenView(it, card.owner, card.screen) }, modifier = Modifier.fillMaxSize())
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = if (picture) 0.dp else 4.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            card.packageName?.let { AppIcon(it, 24.dp) }
            Text(card.title.replaceFirstChar(Char::uppercase), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ActionButton(Icons.Rounded.Fullscreen, "Full screen", { AppScreenActivity.showFullScreen(context, card.owner) }, STAGE_BUTTON)
            MoreButton("More for ${card.title}", listOf(
                listOf(MenuEntry("Pop out", Icons.Outlined.PictureInPictureAlt) { HiddenScreenPopups.show(context, card.owner, card.screen) }),
                listOf(MenuEntry(if (card.agentWorking) "Stop the agent and close its screen" else "Close the app and its screen", Icons.Rounded.Close,
                    destructive = true) { card.screen?.let(AppScreens::close) }),
            ), STAGE_BUTTON)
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
