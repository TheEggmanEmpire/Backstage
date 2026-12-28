package moe.n4tsu.dextop

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.eggman.backstage.host.PlayDesktopPrerequisite
import com.eggman.backstage.privileged.PrivilegeProviders
import com.eggman.backstage.privileged.ShizukuSetup

internal object PlayDesktopStart {
    fun prerequisite(activity: Activity, requiresOverlay: Boolean): Map<String, Any?> {
        BackstageDesktopBridge.privilegedAvailable()
        val blocker = PlayDesktopPrerequisite.check(ShizukuSetup.current(activity))?.name
            ?: "OVERLAY_PERMISSION".takeIf { requiresOverlay && !Settings.canDrawOverlays(activity) }
        return mapOf("blocker" to blocker)
    }

    fun openManager(activity: Activity): Boolean {
        val intent = ShizukuSetup.openShizuku(activity) ?: error("Could not open Stellar or Shizuku Plus.")
        activity.startActivity(intent)
        return true
    }

    fun openDownload(activity: Activity, manager: String?): Boolean {
        val link = when (manager) {
            "stellar" -> PrivilegeProviders.STELLAR_DOWNLOAD
            "shizukuPlus" -> PrivilegeProviders.SHIZUKU_PLUS_DOWNLOAD
            else -> error("Unknown desktop privilege manager.")
        }
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        return true
    }

    fun openOverlaySettings(activity: Activity): Boolean {
        try {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
        return true
    }
}
