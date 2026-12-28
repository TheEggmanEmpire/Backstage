package com.eggman.backstage.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.eggman.backstage.host.PlayDesktopPrerequisite
import com.eggman.backstage.privileged.ShizukuSetup

/** Missing privilege requirements for the Play desktop's Start button. */
internal object DesktopStartGuard {
    data class Action(val label: String, val run: (Context) -> Unit)
    data class Blocker(val title: String, val message: String, val actions: List<Action>)

    /** Full screen and the popup are windows over other apps. */
    val OVERLAY = Blocker("Display over other apps", "Allow Backstage to display over other apps for the full-screen or floating desktop.",
        listOf(Action("Open settings") { start(it, Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${it.packageName}"))) }))

    fun blocker(context: Context): Blocker? =
        message(PlayDesktopPrerequisite.check(ShizukuSetup.current(context)))

    fun message(prerequisite: PlayDesktopPrerequisite?): Blocker? = when (prerequisite) {
        null -> null
        PlayDesktopPrerequisite.MANAGER_MISSING -> Blocker("Stellar or Shizuku Plus needed",
            "The desktop needs Stellar or Shizuku Plus. Install one, start it and allow Backstage.",
            listOf(Action("Get Stellar") { open(it, com.eggman.backstage.privileged.PrivilegeProviders.STELLAR_DOWNLOAD) },
                Action("Get Shizuku Plus") { open(it, com.eggman.backstage.privileged.PrivilegeProviders.SHIZUKU_PLUS_DOWNLOAD) }))
        PlayDesktopPrerequisite.MANAGER_STOPPED -> Blocker("Stellar or Shizuku Plus is not running",
            "Start Stellar or Shizuku Plus, then tap Start again.",
            listOf(Action("Open it") { c -> ShizukuSetup.openShizuku(c)?.let { start(c, it) } }))
        PlayDesktopPrerequisite.MANAGER_PERMISSION -> Blocker("Permission needed",
            "Allow Backstage in Stellar or Shizuku Plus, then tap Start again.",
            listOf(Action("Allow") { ShizukuSetup.requestPermission() }))
    }

    private fun open(context: Context, url: String) { start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
}
