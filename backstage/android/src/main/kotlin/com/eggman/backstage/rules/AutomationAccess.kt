package com.eggman.backstage.rules

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import com.eggman.backstage.BuildConfig
import com.eggman.backstage.agent.api.Target

object AutomationAccess {
    fun notificationGranted(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)
        ?.isNotificationListenerAccessGranted(ComponentName(context, RuleNotificationListener::class.java)) == true

    fun notificationsEnabled(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    fun targetProblem(target: Target): String? = if (BuildConfig.PLAY_DISTRIBUTION && target in setOf(Target.HIDDEN, Target.DESKTOP)) {
        "This target requires privileged display access, which is unavailable in this build."
    } else null

    fun ruleProblem(context: Context, rule: NotificationRule): String? = when {
        !notificationGranted(context) -> "Needs notification access."
        !notificationsEnabled(context) -> "Needs permission to show approval notifications."
        !com.eggman.backstage.notify.Notifications.ruleApprovalAvailable(context) -> "Enable the automation approval notification channel."
        else -> targetProblem(rule.target)
    }

    fun eventProblem(context: Context, trigger: DeviceEventTrigger): String? {
        targetProblem(trigger.target)?.let { return it }
        if (trigger.kind.bluetooth) {
            if (!has(context, Manifest.permission.BLUETOOTH_CONNECT)) return "Needs Nearby devices permission."
            if (bondedDevices(context).none { it.first.equals(trigger.device, ignoreCase = true) }) return "Pair this Bluetooth device first."
        }
        if (trigger.kind.wifi && trigger.device.isNotEmpty()) {
            if (BuildConfig.PLAY_DISTRIBUTION) {
                return "A named Wi-Fi network needs background location, which is unavailable in this build. Leave the name blank for any network."
            }
            if (!has(context, Manifest.permission.ACCESS_FINE_LOCATION) || !has(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                return "A named Wi-Fi network needs precise location access, including in the background."
            }
            if (context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true) return "Turn on Location to read Wi-Fi names."
        }
        return null
    }

    fun has(context: Context, permission: String): Boolean = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    fun bondedDevices(context: Context): List<Pair<String, String>> {
        if (!has(context, Manifest.permission.BLUETOOTH_CONNECT)) return emptyList()
        return runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                .map { it.address to (it.name ?: it.address) }.sortedBy { it.second }
        }.getOrDefault(emptyList())
    }
}
