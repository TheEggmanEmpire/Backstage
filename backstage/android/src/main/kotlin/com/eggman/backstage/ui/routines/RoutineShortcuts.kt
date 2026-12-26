package com.eggman.backstage.ui.routines

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eggman.backstage.R
import com.eggman.backstage.routines.Routine
import com.eggman.backstage.routines.RoutineTools
import com.eggman.backstage.ui.theme.BackstageTheme

internal object RoutineShortcuts {
    const val ACTION = "com.eggman.backstage.action.SHOW_ROUTINE"
    const val ID = "com.eggman.backstage.extra.ROUTINE_ID"

    fun pin(context: Context, routine: Routine): String {
        val manager = context.getSystemService(ShortcutManager::class.java)
        if (manager?.isRequestPinShortcutSupported != true) return "This launcher does not support pinned shortcuts."
        return try {
            val intent = Intent(context, RoutineShortcutActivity::class.java).setAction(ACTION).putExtra(ID, routine.id)
            val shortcut = ShortcutInfo.Builder(context, shortcutId(routine.id))
                .setShortLabel(routine.name.take(40))
                .setLongLabel(routine.name)
                .setIcon(Icon.createWithResource(context, R.mipmap.bs_ic_launcher))
                .setIntent(intent)
                .build()
            if (manager.requestPinShortcut(shortcut, null)) "Confirm the pin in your launcher."
            else "The launcher declined the pin request."
        } catch (_: RuntimeException) {
            "Android could not request the shortcut. Try from the unlocked app."
        }
    }

    fun disable(context: Context, id: String) {
        runCatching { context.getSystemService(ShortcutManager::class.java)?.disableShortcuts(listOf(shortcutId(id))) }
    }

    private fun shortcutId(id: String) = "routine-$id"
}

/** The private shortcut destination opens the run form and waits for the user's Run button. */
class RoutineShortcutActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = if (intent.action == RoutineShortcuts.ACTION) intent.getStringExtra(RoutineShortcuts.ID) else null
        val routine = id?.let { RoutineTools.store(this).list().firstOrNull { r -> r.id == it } }
        setContent {
            BackstageTheme {
                var ready by remember { mutableStateOf(routine != null) }
                Column(Modifier.padding(20.dp)) {
                    if (routine == null) Text("This routine is unavailable.")
                    else if (ready) RunRoutineDialog(routine, ::finish) { ready = false }
                    else RoutineRunStatus(routine.id, ::finish)
                    TextButton(onClick = ::finish) { Text("Close") }
                }
            }
        }
    }
}
