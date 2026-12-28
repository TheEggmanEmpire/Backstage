package com.eggman.backstage.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.eggman.backstage.agent.SessionStop
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.host.DesktopHost.Presentation
import com.eggman.backstage.host.DesktopHostExtras
import com.eggman.backstage.host.PreviewHealth
import com.eggman.backstage.shell.ShellLifecycle
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.AgentViewModel
import com.eggman.backstage.ui.Choice
import com.eggman.backstage.ui.ChoiceMenu
import com.eggman.backstage.ui.desktop.DesktopSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The DeX desktop at the top of the start screen: start and stop it, choose its resolution, and watch and touch it live.
 * Pure rules here, unit-tested; the pane below binds [ChatPlayerView] as the IN_APP player through the host
 * ([DesktopHostExtras.setChatPlayerSurface]).
 *
 * While the start screen shows with the DeX desktop or Auto chip, a running desktop plays here by itself ([autoShow]).
 * With another chip only the title row with its buttons stays, and the desktop stays where it is.
 */
object DesktopPaneRules {
    enum class Content { PLAYER, STATUS, START }

    const val TITLE = "DeX desktop"
    const val START = "Start"
    const val START_BACKGROUND = "Backstage (background, for the agent)"
    const val START_DEXTOP = "Dextop (normal, full screen)"
    const val STOP = "Stop the desktop"
    const val BACKGROUND = "Play in background"
    const val OPTIONS = "Launcher, workspaces and orientation"
    const val REFRESH = "Refresh picture"
    const val REFRESH_GAP_MS = 300L
    /** At most one automatic desktop restart for a black picture in this time. */
    const val RESTART_GAP_MS = 10 * 60_000L
    const val COLLAPSE = "Hide the desktop view"
    const val EXPAND = "Show the desktop view"
    const val SHOW_HERE = "Show it in the chat"

    /**
     * The picture is only for a desktop task (the DeX desktop or Auto chip) on a build with the desktop; never with Phone, nor while the
     * running task works on the phone ([com.eggman.backstage.shell.ShellLifecycle.phoneMode]).
   */
    fun playsHere(target: Target, hostPresent: Boolean, phoneMode: Boolean = false): Boolean =
        hostPresent && (target == Target.DESKTOP || target == Target.AUTO) && !phoneMode

    /** IN_APP: the picture. No session: a Start button. Otherwise a status line while it moves here (or stays away). */
    fun content(presentation: Presentation): Content = when (presentation) {
        Presentation.NONE -> Content.START
        Presentation.IN_APP -> Content.PLAYER
        Presentation.MINI, Presentation.HIDDEN, Presentation.FULL -> Content.STATUS
    }

    /**
     * The chat player takes a running desktop by itself while the start screen shows ([onScreen]): the popup and the
     * background come here. Full screen is the user's explicit choice and is left alone, and so is a popup or background
     * the user picked with this pane's own buttons ([userMovedIt]) until they leave the screen or show it here again.
   */
    fun autoShow(presentation: Presentation, onScreen: Boolean, userMovedIt: Boolean): Presentation? =
        if (onScreen && !userMovedIt && (presentation == Presentation.MINI || presentation == Presentation.HIDDEN)) Presentation.IN_APP
        else null

    /**
     * A third of the screen, a fifth while a question waits ([compact]); with the keyboard up less, so the conversation stays readable while typing, and no picture
     * at all (0) where the input row would not fit under it.
     */
    fun maxHeightDp(screenDp: Int, keyboardDp: Int, compact: Boolean = false): Int = when {
        keyboardDp <= 0 -> screenDp / if (compact) 5 else 3
        screenDp - keyboardDp < 400 -> 0
        else -> (screenDp - keyboardDp) / 5
    }

    fun status(presentation: Presentation): String = when (presentation) {
        Presentation.IN_APP -> "live"
        Presentation.MINI -> "in the popup"
        Presentation.HIDDEN -> "in the background"
        Presentation.FULL -> "full screen"
        Presentation.NONE -> "not running"
    }
}

/** When the desktop was last restarted for a black picture (elapsed realtime). */
private var lastPictureRestart = 0L

/**
 * [screensFirst]: the per-app screens have the live area (chosen, or the running task works there), so only the title row
 * stays here. [compact]: a question waits below and gets the room.
 */
@Composable
internal fun DesktopPane(vm: AgentViewModel, modifier: Modifier = Modifier, screensFirst: Boolean = false, compact: Boolean = false) {
    val host = remember { AgentAccess.host() } ?: return
    val target by vm.target.collectAsState()
    val phoneMode by ShellLifecycle.phoneMode.collectAsState()
    val playsHere = !screensFirst && DesktopPaneRules.playsHere(target, hostPresent = true, phoneMode = phoneMode)
    val context = androidx.compose.ui.platform.LocalContext.current
    val pages = remember(context) { DesktopSettings.available(context) }
    fun now(): Presentation = runCatching { if (host.sessionActive()) host.presentation() else Presentation.NONE }.getOrDefault(Presentation.NONE)
    var presentation by remember { mutableStateOf(now()) }
    var geometry by remember { mutableStateOf(runCatching { host.geometry() }.getOrNull()) }
    DisposableEffect(host) {
        val listener = object : DesktopHost.Listener {
            override fun onDesktopChanged(g: DesktopHost.Geometry?, p: Presentation) {
                geometry = g
                presentation = if (g == null) Presentation.NONE else p
            }
        }
        host.addListener(listener)
        // A change between the first read and the listener's registration.
        presentation = now()
        geometry = runCatching { host.geometry() }.getOrNull()
        onDispose { host.removeListener(listener) }
    }
    if (geometry != null && host.externalDesktop()) {
        Row(modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Using Samsung DeX on the external monitor", Modifier.weight(1f).padding(vertical = 12.dp),
                style = MaterialTheme.typography.labelLarge)
            if (pages) TextButton(onClick = { DesktopSettings.open(context) }) { Text("Options") }
        }
        return
    }
    var collapsed by remember { mutableStateOf(vm.settings.agentDesktopCollapsed) }
    var starting by remember { mutableStateOf(false) }
    var startProblem by remember { mutableStateOf<DesktopStartGuard.Blocker?>(null) }
    startProblem?.let { problem ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { startProblem = null },
            title = { Text(problem.title) },
            text = { Text(problem.message) },
            confirmButton = {
                Row {
                    problem.actions.forEach { action ->
                        TextButton(onClick = { action.run(context); startProblem = null }) { Text(action.label) }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { startProblem = null }) { Text("Close") } },
        )
    }
    // Only a start screen that shows (started) may take the desktop.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val onScreen = lifecycle.isAtLeast(Lifecycle.State.STARTED) && playsHere
    var userMovedIt by remember { mutableStateOf(false) }
    LaunchedEffect(onScreen) { if (!onScreen) userMovedIt = false }
    fun present(p: Presentation) {
        if (p == Presentation.IN_APP) ShellLifecycle.clearKeepBackground()
        val window = p == Presentation.FULL || p == Presentation.MINI
        if (window && com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION && !android.provider.Settings.canDrawOverlays(context)) {
            startProblem = DesktopStartGuard.OVERLAY
            return
        }
        SurfaceScope.launch { runCatching { host.setPresentation(p) } }
    }
    fun moveAway(p: Presentation) { userMovedIt = true; present(p) }
    var player by remember { mutableStateOf<ChatPlayerView?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val mayShow by rememberUpdatedState(onScreen && !userMovedIt)
    /** Re-route the display to the player: the same hide-and-show that brings back a black preview by hand. */
    fun refreshPicture() {
        if (refreshing) return
        refreshing = true
        SurfaceScope.launch {
            try {
                host.setPresentation(Presentation.HIDDEN)
                kotlinx.coroutines.delay(DesktopPaneRules.REFRESH_GAP_MS)
                // Whatever the user chose in the meantime stays.
                if (mayShow && now() == Presentation.HIDDEN) host.setPresentation(Presentation.IN_APP)
            } catch (e: Exception) {
                android.util.Log.w("DesktopPane", "refreshing the picture failed", e)
            } finally {
                refreshing = false
            }
        }
    }
    // Repairs since the last good picture. They outlive the player, which each repair replaces.
    val repairs = remember { intArrayOf(0) }
    LaunchedEffect(onScreen, presentation == Presentation.NONE) { repairs[0] = 0 }
    LaunchedEffect(player, onScreen) {
        val watched = player ?: return@LaunchedEffect
        if (!onScreen) return@LaunchedEffect
        kotlinx.coroutines.delay(PreviewHealth.CHECK_DELAY_MS)
        val black = watched.isBlack() ?: return@LaunchedEffect
        fun busy() = SessionStop.agentActive(vm.agent.value)
        val time = android.os.SystemClock.elapsedRealtime()
        val restarted = lastPictureRestart != 0L && time - lastPictureRestart < DesktopPaneRules.RESTART_GAP_MS
        when (PreviewHealth.next(black, repairs[0], restarted, busy())) {
            PreviewHealth.Action.REBIND -> { repairs[0]++; refreshPicture() }
            PreviewHealth.Action.RESTART -> {
                repairs[0]++
                lastPictureRestart = time
                SurfaceScope.launch {
                    if (mayShow && !busy() && now() == Presentation.IN_APP)
                        runCatching { (host as? DesktopHostExtras)?.restartDesktop(Presentation.IN_APP) }
                }
            }
            PreviewHealth.Action.NONE -> repairs[0] = 0
            PreviewHealth.Action.GIVE_UP -> Unit
        }
    }
    LaunchedEffect(presentation, onScreen, userMovedIt, refreshing) {
        if (!refreshing) DesktopPaneRules.autoShow(presentation, onScreen, userMovedIt)?.let(::present)
    }
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp().value.toInt() }
    // Without a picture to show, the conversation gets the space while the user types.
    if (keyboard > 0 && !playsHere) return
    val maxHeight = DesktopPaneRules.maxHeightDp(LocalConfiguration.current.screenHeightDp, keyboard, compact).dp
    // A resolution that is still being written; the next start uses it.
    var choosing by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun start() {
        val blocked = if (com.eggman.backstage.BuildConfig.PLAY_DISTRIBUTION) DesktopStartGuard.blocker(context) else null
        if (blocked != null) { startProblem = blocked; return }
        userMovedIt = false
        starting = true
        SurfaceScope.launch {
            choosing?.join()
            val result = runCatching { host.startDesktop(Presentation.HIDDEN, timeoutMs = 10_000) }
            starting = false
            if (result.getOrNull() == null) startProblem = DesktopStartGuard.Blocker("The desktop did not start",
                result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: "The desktop did not finish starting within 10 seconds. Check Stellar or Shizuku Plus and try again.",
                emptyList())
        }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${DesktopPaneRules.TITLE} · ${DesktopPaneRules.status(presentation)}", Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val small = Modifier.size(40.dp)
            if (presentation == Presentation.NONE) StartButton(starting, pages, ::start) {
                ShellLifecycle.expectFullScreen()
                DesktopSettings.open(context, ShellPage.START_DEXTOP)
            }
            else {
                if (presentation != Presentation.IN_APP && playsHere) {
                    IconButton(onClick = { userMovedIt = false; present(Presentation.IN_APP) }, small) { Icon(Icons.Default.PlayArrow, DesktopPaneRules.SHOW_HERE) }
                }
                IconButton(onClick = { present(Presentation.FULL) }, small) { Icon(Icons.Default.Fullscreen, "Full screen") }
                IconButton(onClick = { moveAway(Presentation.MINI) }, small) { Icon(Icons.Default.PictureInPictureAlt, "Pop out") }
                IconButton(onClick = { host.stopDesktop() }, small) { Icon(Icons.Default.StopCircle, DesktopPaneRules.STOP) }
            }
            val entries = buildList<Pair<String, () -> Unit>> {
                if (presentation == Presentation.IN_APP) add(DesktopPaneRules.REFRESH to { refreshPicture() })
                if (presentation != Presentation.NONE && presentation != Presentation.HIDDEN) add(DesktopPaneRules.BACKGROUND to { moveAway(Presentation.HIDDEN) })
                if (pages) add(DesktopPaneRules.OPTIONS to { DesktopSettings.open(context); Unit })
            }
            if (entries.isNotEmpty()) MoreMenu(entries, small)
            if (playsHere || presentation == Presentation.NONE) IconButton(onClick = { collapsed = !collapsed; vm.settings.agentDesktopCollapsed = collapsed }, small) {
                Icon(if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    if (collapsed) DesktopPaneRules.EXPAND else DesktopPaneRules.COLLAPSE)
            }
        }
        if (collapsed) return@Column
        // Without a picture there is only the resolution of the next start: the space belongs to the conversation.
        if (DesktopPaneRules.content(presentation) == DesktopPaneRules.Content.START) {
            if (keyboard == 0) ResolutionMenu(host as? DesktopHostExtras, lifecycle.isAtLeast(Lifecycle.State.STARTED), pages) { choosing = it }
            return@Column
        }
        if (!playsHere) return@Column
        if (maxHeight <= 0.dp) return@Column
        val g = geometry
        val aspect = if (g != null && g.width > 0 && g.height > 0) g.width.toFloat() / g.height else 16f / 9f
        Box(
            Modifier.fillMaxWidth().heightIn(max = maxHeight).aspectRatio(aspect, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            when (DesktopPaneRules.content(presentation)) {
                DesktopPaneRules.Content.PLAYER -> ChatPlayer(host as? DesktopHostExtras, g?.width ?: 0, g?.height ?: 0) { player = it }
                DesktopPaneRules.Content.STATUS -> Text(DesktopPaneRules.status(presentation).replaceFirstChar { it.uppercase() },
                    color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                DesktopPaneRules.Content.START -> Unit
            }
        }
    }
}

@Composable
private fun StartButton(starting: Boolean, dextop: Boolean, onStart: () -> Unit, onStartDextop: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(enabled = !starting, onClick = { if (dextop) open = true else onStart() }) {
            Text(if (starting) "Starting…" else DesktopPaneRules.START)
            if (dextop && !starting) Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text(DesktopPaneRules.START_BACKGROUND) }, onClick = { open = false; onStart() })
            DropdownMenuItem(text = { Text(DesktopPaneRules.START_DEXTOP) }, onClick = { open = false; onStartDextop() })
        }
    }
}

@Composable
private fun MoreMenu(entries: List<Pair<String, () -> Unit>>, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier) { Icon(Icons.Default.MoreVert, "More for the desktop") }
        DropdownMenu(open, { open = false }) {
            entries.forEach { (label, action) -> DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() }) }
        }
    }
}

/** The resolution the next desktop starts with. Read again when the screen shows or the phone folds. */
@Composable
private fun ResolutionMenu(extras: DesktopHostExtras?, onScreen: Boolean, pages: Boolean, onChoosing: (kotlinx.coroutines.Job) -> Unit) {
    if (extras == null) return
    val context = androidx.compose.ui.platform.LocalContext.current
    var changes by remember { mutableIntStateOf(0) }
    val all by produceState(emptyList<DesktopHostExtras.Resolution>(), onScreen, changes, LocalConfiguration.current) {
        value = withContext(Dispatchers.IO) { runCatching { extras.resolutions() }.getOrDefault(emptyList()) }
    }
    ChoiceMenu("DeX resolution", all.map { Choice(it.id, it.label, it.detail) }, all.firstOrNull { it.selected }?.id,
        onSelect = { id ->
            onChoosing(SurfaceScope.launch {
                withContext(Dispatchers.IO) { runCatching { extras.selectResolution(id) } }
                changes++
            })
        },
        more = if (pages) "Custom resolutions and magnification" to { DesktopSettings.open(context); Unit } else null)
}

/**
 * The player: [ChatPlayerView] fills the box, fits the whole desktop frame into it (letterboxed) and forwards touches
 * through the same fitted rectangle. Its Surface is handed to the host while it exists.
 */
@Composable
private fun ChatPlayer(extras: DesktopHostExtras?, desktopWidth: Int, desktopHeight: Int, onPlayer: (ChatPlayerView?) -> Unit) {
    if (extras == null) return
    AndroidView(
        factory = { context -> ChatPlayerView(context, extras).apply { setDesktopSize(desktopWidth, desktopHeight) }.also(onPlayer) },
        onRelease = { onPlayer(null) },
        modifier = Modifier.fillMaxSize(),
        update = { view -> view.setDesktopSize(desktopWidth, desktopHeight) },
    )
}
