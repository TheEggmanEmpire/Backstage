package com.eggman.backstage.ui.hidden

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.hidden
import com.eggman.backstage.tools.HiddenScreensTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One screen as the pane lists it. */
internal data class HiddenScreenCard(val owner: String, val app: String?, val width: Int, val height: Int, val screen: HiddenScreen? = null) {
    val title: String get() = (if (HiddenScreenHost.isUsers(owner)) "" else "Agent · ") + (app ?: "no app open")
}

internal object HiddenScreensPaneRules {
    /** Subagents show their screens in their own card. */
    fun listed(owner: String): Boolean = owner == HiddenScreenHost.MAIN_OWNER || HiddenScreenHost.isUsers(owner)
    fun visible(hiddenChosen: Boolean, cards: List<HiddenScreenCard>): Boolean = hiddenChosen || cards.isNotEmpty()
    /** Whether [roomDp] of height leaves space for live pictures above the conversation. */
    fun pictures(roomDp: Int): Boolean = roomDp >= 560
    fun canAdd(open: Int, problem: String?): Boolean = problem == null && open < HiddenScreenHost.MAX_SCREENS
}

private suspend fun cards(): List<HiddenScreenCard> = withContext(Dispatchers.IO) {
    DesktopHosts.hidden()?.hiddenScreens().orEmpty().filter { HiddenScreensPaneRules.listed(it.owner) }.map { screen ->
        HiddenScreenCard(screen.owner, HiddenScreensTool.appOn(screen), screen.width, screen.height, screen)
    }
}

/** The hidden screens at the top of the chat: live and touchable, with pop-out, full screen and "open another". */
@Composable
internal fun HiddenScreensPane(
    hiddenChosen: Boolean, agentActive: Boolean, onStopAgent: () -> Unit, modifier: Modifier = Modifier,
) {
    val host = DesktopHosts.hidden() ?: return
    var cards by remember { mutableStateOf(emptyList<HiddenScreenCard>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var desktopShown by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf<HiddenScreenCard?>(null) }
    val popped by HiddenScreenPopups.shown.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(host) {
        while (true) {
            cards = cards()
            problem = withContext(Dispatchers.IO) { runCatching { host.hiddenScreenProblem() }.getOrNull() }
            desktopShown = withContext(Dispatchers.IO) {
                runCatching { DesktopHosts.current?.let { it.geometry() != null && !it.externalDesktop() } }.getOrNull() == true
            }
            delay(1_000)
        }
    }
    if (!HiddenScreensPaneRules.visible(hiddenChosen, cards)) return
    fun openApp(app: InstalledApp) {
        picking = false
        opening = app.label
        failure = null
        SurfaceScope.launch {
            failure = HiddenScreensTool.openForUser(host, app.packageName).problem
            opening = null
        }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (cards.isEmpty()) "Hidden screens" else "Hidden screens · ${cards.size}", Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge)
            IconButton(onClick = { picking = true }, enabled = opening == null && HiddenScreensPaneRules.canAdd(host.hiddenScreens().size, problem)) {
                Icon(Icons.Default.Add, "Open an app on a new hidden screen")
            }
        }
        val line = opening?.let { "Opening $it…" } ?: failure ?: problem ?: "The agent's screen shows here while it works. Tap + to open one yourself.".takeIf { cards.isEmpty() }
        line?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                color = if (it == failure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The conversation, questions and the input row come first: with little room left (keyboard, landscape, split
        // screen) only the titles and buttons stay.
        val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp().value.toInt() }
        val room = LocalConfiguration.current.screenHeightDp - keyboard
        // The chat shows one live area at a time: next to the desktop only the titles and buttons stay.
        val pictures = HiddenScreensPaneRules.pictures(room) && (hiddenChosen || !desktopShown)
        val height = (room / 3).coerceIn(160, 320).dp
        if (cards.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            cards.forEach { card ->
                key(card.screen ?: card.owner) {
                    val width = (height * (card.width.toFloat() / card.height.coerceAtLeast(1))).coerceAtLeast(148.dp)
                    Column(Modifier.width(width)) {
                        if (pictures) Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                            if (card.owner in popped) TextButton(onClick = { HiddenScreenPopups.hide(card.owner) }) { Text("Popped out. Show here") }
                            else AndroidView(factory = { HiddenScreenView(it, card.owner, card.screen) }, modifier = Modifier.fillMaxSize())
                        }
                        Text(card.title, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row {
                            val small = Modifier.size(36.dp)
                            IconButton(onClick = { HiddenScreenPopups.show(context, card.owner, card.title, card.screen) }, small) { Icon(Icons.Default.PictureInPictureAlt, "Pop out") }
                            IconButton(onClick = { expanded = card }, small) { Icon(Icons.Default.Fullscreen, "Full screen") }
                            IconButton(onClick = {
                                // A card can outlive its screen for a moment: then there is nothing left to stop or close.
                                val screen = card.screen
                                if (screen?.open == true) {
                                    HiddenScreenPopups.hide(card.owner)
                                    // Without its screen the agent would open a new one: closing it also stops the task there.
                                    if (!HiddenScreenHost.isUsers(card.owner) && agentActive) onStopAgent()
                                    SurfaceScope.launch(Dispatchers.IO) { runCatching { screen.close() } }
                                }
                            }, small) { 
                                Icon(Icons.Default.Close, if (!HiddenScreenHost.isUsers(card.owner) && agentActive) "Stop the agent and close its screen"
                                    else "Close this hidden screen and its app")
                             }
                        }
                    }
                }
            }
        }
    }
    if (picking) AppPicker({ picking = false }, ::openApp)
    expanded?.let { card -> FullScreen(card) { expanded = null } }
}

@Composable
private fun FullScreen(card: HiddenScreenCard, onClose: () -> Unit) {
    val owner = card.owner
    DisposableEffect(owner) {
        HiddenScreenPopups.fullScreen += owner
        onDispose { HiddenScreenPopups.fullScreen -= owner }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        SurfaceScope.launch(Dispatchers.IO) {
                            runCatching { card.screen?.key(KeyEvent.KEYCODE_BACK) }
                        }
                    }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back in the app") }
                    Text(card.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close full screen") }
                }
                AndroidView(factory = { HiddenScreenView(it, owner, card.screen, onClose) }, modifier = Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

internal data class InstalledApp(val label: String, val packageName: String)

private fun launchableApps(context: Context): List<InstalledApp> {
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return context.packageManager.queryIntentActivities(query, 0)
        .filter { it.activityInfo.packageName != context.packageName }
        .map { InstalledApp(it.loadLabel(context.packageManager).toString(), it.activityInfo.packageName) }
        .distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
}

@Composable
private fun AppPicker(onDismiss: () -> Unit, onPick: (InstalledApp) -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var filter by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { launchableApps(context) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open on a hidden screen") },
        text = {
            Column {
                OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search apps") })
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(apps.orEmpty().filter { it.label.contains(filter.trim(), ignoreCase = true) }, key = { it.packageName }) { app ->
                        Text(app.label, Modifier.fillMaxWidth().clickable { onPick(app) }.padding(vertical = 12.dp))
                    }
                }
                if (apps == null) Text("Loading apps…")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
