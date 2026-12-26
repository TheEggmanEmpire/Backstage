package com.eggman.backstage.rules

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.agent.api.TaskRequest
import com.eggman.backstage.schedule.Schedules

enum class DeviceEventKind(val label: String) {
    WIFI_CONNECTED("Wi-Fi connected"), WIFI_DISCONNECTED("Wi-Fi disconnected"),
    BLUETOOTH_CONNECTED("Bluetooth device connected"), BLUETOOTH_DISCONNECTED("Bluetooth device disconnected"),
    CHARGING_STARTED("Charging started"), CHARGING_STOPPED("Charging stopped"), BATTERY_BELOW("Battery below threshold");
    val wifi: Boolean get() = this == WIFI_CONNECTED || this == WIFI_DISCONNECTED
    val bluetooth: Boolean get() = this == BLUETOOTH_CONNECTED || this == BLUETOOTH_DISCONNECTED
}

data class DeviceEventTrigger(
    val id: String,
    val name: String,
    val kind: DeviceEventKind,
    val instruction: String,
    val enabled: Boolean = true,
    val target: Target = Target.AUTO,
    val device: String = "",
    val batteryPercent: Int = 20,
    val savedInUi: Boolean = true,
) {
    fun validate(): DeviceEventTrigger = apply {
        require(id.isNotBlank() && id.length <= 128) { "Invalid trigger ID." }
        require(name.isNotBlank() && name.length <= 120) { "Enter a name of up to 120 characters." }
        require(instruction.isNotBlank() && instruction.length <= 8_000) { "Enter an instruction of up to 8,000 characters." }
        require(batteryPercent in 1..100) { "Battery threshold must be 1–100%." }
        require(device.length <= 120 && (!kind.bluetooth || MAC.matches(device))) { "Select a paired Bluetooth device." }
    }

    fun request(runTarget: Target): TaskRequest = TaskRequest(
        prompt = instruction,
        source = Source.EVENT,
        target = runTarget,
        interactive = false,
        timeoutMs = Schedules.RUN_TIMEOUT_MS,
        waiverText = instruction.takeIf { savedInUi },
        attachments = mapOf("conversation" to "new"),
    )

    companion object {
        private val MAC = Regex("(?i)([0-9A-F]{2}:){5}[0-9A-F]{2}")
    }
}

internal data class DeviceEvent(
    val kind: DeviceEventKind,
    val device: String? = null,
    val previousPercent: Int? = null,
    val percent: Int? = null,
    val namedOnly: Boolean = false,
) {
    fun matches(trigger: DeviceEventTrigger): Boolean {
        if (kind != trigger.kind) return false
        return when {
            kind == DeviceEventKind.BATTERY_BELOW ->
                previousPercent != null && percent != null && previousPercent >= trigger.batteryPercent && percent < trigger.batteryPercent
            kind.bluetooth -> trigger.device.equals(device, ignoreCase = true)
            kind.wifi -> (!namedOnly && trigger.device.isEmpty()) || (trigger.device.isNotEmpty() && trigger.device == device)
            else -> true
        }
    }
}

internal class EventDebounce {
    private val events = mutableMapOf<String, Long>()
    fun accept(triggerId: String, now: Long): Boolean {
        events.entries.removeAll { now - it.value >= 30_000 }
        if (triggerId in events) return false
        events[triggerId] = now
        return true
    }
}
