package com.eggman.backstage.ui.hidden

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleStartEffect
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.hidden
import com.eggman.backstage.shell.ShellLifecycle
import com.eggman.backstage.tools.HiddenScreensTool
import com.eggman.backstage.ui.components.ActionButton
import com.eggman.backstage.ui.components.Emphasis
import com.eggman.backstage.ui.components.SearchField
import com.eggman.backstage.ui.theme.BackstageTheme
import com.eggman.backstage.ui.theme.MatchSystemBars
import com.eggman.backstage.ui.theme.fillScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the per-app screens need the whole phone screen for: one of them in full screen, or the list of apps to open on
 * a new one. The chat and the floating windows all open it.
 */
class AppScreenActivity : ComponentActivity(), ShellLifecycle.OverThePhone {
    private var owner by mutableStateOf<String?>(null)
    /** Counts the times it was opened: the same agent can have another screen the next time. */
    private var opened by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        fillScreen()
        super.onCreate(savedInstanceState)
        owner = intent.getStringExtra(EXTRA_OWNER)
        setContent {
            BackstageTheme {
                val shown = owner
                if (shown == null) {
                    MatchSystemBars()
                    AppPicker(::finish) { app -> AppScreens.open(app.label, app.packageName); finish() }
                } else key(shown, opened) { FullScreen(shown) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        opened++
        owner = intent.getStringExtra(EXTRA_OWNER)
    }

    @Composable
    private fun FullScreen(owner: String) {
        val screen: HiddenScreen? = remember { DesktopHosts.hidden()?.hiddenScreens()?.firstOrNull { it.owner == owner } }
        if (screen == null) {
            LaunchedEffect(Unit) { finish() }
            return
        }
        // Only while it is on screen: behind another app nobody watches it.
        LifecycleStartEffect(Unit) {
            HiddenScreenPopups.fullScreen += owner
            // One place to touch the app at a time.
            HiddenScreenPopups.hide(owner)
            onStopOrDispose { HiddenScreenPopups.fullScreen -= owner }
        }
        val app by produceState<com.eggman.backstage.host.DesktopTask?>(null) {
            while (true) {
                value = withContext(Dispatchers.IO) { HiddenScreensTool.taskOn(screen) }
                delay(1_000)
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActionButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back in the app", {
                        SurfaceScope.launch(Dispatchers.IO) { runCatching { screen.key(KeyEvent.KEYCODE_BACK) } }
                    })
                    app?.let { AppIcon(it.packageName, 24.dp) }
                    Text(app?.name.orEmpty(), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ActionButton(Icons.Outlined.PictureInPictureAlt, "Pop out", { HiddenScreenPopups.show(this@AppScreenActivity, owner, screen); finish() })
                    ActionButton(Icons.Rounded.FullscreenExit, "Leave full screen", ::finish)
                    ActionButton(Icons.Rounded.Close, "Close the app and its screen", { AppScreens.close(screen); finish() }, emphasis = Emphasis.DANGER)
                }
                AndroidView(factory = { HiddenScreenView(it, owner, screen, ::finish) }, modifier = Modifier.weight(1f).fillMaxWidth())
            }
        }
    }

    companion object {
        private const val EXTRA_OWNER = "owner"

        fun showFullScreen(context: Context, owner: String): Boolean = start(context, owner)
        fun pickApp(context: Context): Boolean = start(context, null)

        private fun start(context: Context, owner: String?): Boolean {
            val intent = Intent(context, AppScreenActivity::class.java).putExtra(EXTRA_OWNER, owner)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            return runCatching { context.startActivity(intent, options.toBundle()) }
                .onFailure { Log.w("BackstageAppScreen", "Screen refused", it) }.isSuccess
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
internal fun AppPicker(onDismiss: () -> Unit, onPick: (InstalledApp) -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var filter by remember { mutableStateOf("") }
    // Kept while the list is open: scrolling back never loads an icon twice.
    val icons = remember { java.util.concurrent.ConcurrentHashMap<String, Bitmap>() }
    LaunchedEffect(Unit) { apps = withContext(Dispatchers.IO) { launchableApps(context) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open on a per-app screen") },
        text = {
            Column {
                SearchField(filter, { filter = it }, "Search apps", Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(apps.orEmpty().filter { it.label.contains(filter.trim(), ignoreCase = true) }, key = { it.packageName }) { app ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(app) }.padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(app.packageName, 40.dp, icons)
                            Text(app.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (apps == null) Text("Loading apps…")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun AppIcon(packageName: String, size: androidx.compose.ui.unit.Dp, loaded: MutableMap<String, Bitmap>? = null) = androidx.compose.runtime.key(packageName, size) {
    val context = LocalContext.current
    val side = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val icon by produceState(loaded?.get(packageName)) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(packageName).toBitmap(side, side) }.getOrNull()
        }?.also { loaded?.put(packageName, it) }
    }
    Box(Modifier.size(size)) { icon?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) } }
}

