package com.eggman.backstage.ui.desktop

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eggman.backstage.entry.EntryRouter
import com.eggman.backstage.notify.SessionNotification
import com.eggman.backstage.shell.ShellPage
import com.eggman.backstage.ui.Section
import com.eggman.backstage.ui.openPage

/**
 * The desktop's own page (app launcher, workspaces, orientation, first-time and privilege setup) of the Flutter side.
 * The library never links against Dextop: the activity is named, not referenced, and the entry is hidden when it is not
 * in the app (standalone library builds, tests).
 */
object DesktopSettings {
    const val LABEL = "Desktop settings"
    const val DESCRIPTION = "Dextop's own settings: display and DeX options, workspaces, Linux apps, and its first-time " +
        "and privilege setup."

    private fun intent(context: Context, page: ShellPage): Intent? = SessionNotification.pagesIntent(context)
        ?.putExtra(ShellPage.EXTRA, page.wireName)
        ?.putExtra(EntryRouter.EXTRA_TRUST, EntryRouter.trustToken)
        ?.apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    /** The page is part of this app (always in Backstage builds). */
    fun available(context: Context): Boolean = runCatching { SessionNotification.pagesIntent(context) != null }.getOrDefault(false)

    /** False when the page is not part of this app or the start is refused. */
    fun open(context: Context, page: ShellPage = ShellPage.DESKTOP): Boolean = runCatching {
        if (context is Activity) openPage(context, page) else context.startActivity(intent(context, page) ?: return false)
        available(context)
    }.getOrDefault(false)
}

/** "Desktop settings" button; nothing when Dextop's UI is not part of the app. */
@Composable
fun DesktopSettingsButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val available = remember(context) { DesktopSettings.available(context) }
    if (!available) return
    FilledTonalButton(onClick = { DesktopSettings.open(context) }, modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(DesktopSettings.LABEL)
        }
    }
}

/** Section with the "Desktop settings" button (Desktop tab, Settings); nothing when Dextop's UI is not part of the app. */
@Composable
fun DesktopSettingsSection() {
    val context = LocalContext.current
    if (!remember(context) { DesktopSettings.available(context) }) return
    Section(DesktopSettings.LABEL, DesktopSettings.DESCRIPTION) { DesktopSettingsButton() }
}
