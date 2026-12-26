package com.eggman.backstage.rules

import com.eggman.backstage.agent.api.Source
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.schedule.ScheduleRunPolicy
import org.junit.Assert.*
import org.junit.Test

class DeviceEventPolicyTest {
    private val wifi = DeviceEventTrigger("wifi", "Home Wi-Fi", DeviceEventKind.WIFI_CONNECTED, "Read the calendar",
        device = "Home")
    private val battery = wifi.copy(id = "battery", kind = DeviceEventKind.BATTERY_BELOW, device = "", batteryPercent = 20)

    @Test fun filtersNetworkAndDeviceAndOnlyFiresOnBatteryThresholdCrossing() {
        assertTrue(DeviceEvent(DeviceEventKind.WIFI_CONNECTED, "Home").matches(wifi))
        assertFalse(DeviceEvent(DeviceEventKind.WIFI_CONNECTED, "home").matches(wifi))
        assertFalse(DeviceEvent(DeviceEventKind.WIFI_CONNECTED).matches(wifi))
        assertTrue(DeviceEvent(DeviceEventKind.WIFI_CONNECTED).matches(wifi.copy(device = "")))
        assertFalse(DeviceEvent(DeviceEventKind.WIFI_CONNECTED, "Home", namedOnly = true).matches(wifi.copy(device = "")))
        val bluetooth = wifi.copy(kind = DeviceEventKind.BLUETOOTH_CONNECTED, device = "12:34:56:78:9A:BC")
        assertTrue(DeviceEvent(DeviceEventKind.BLUETOOTH_CONNECTED, "12:34:56:78:9a:bc").matches(bluetooth))
        assertFalse(DeviceEvent(DeviceEventKind.BLUETOOTH_DISCONNECTED, "12:34:56:78:9a:bc").matches(bluetooth))
        assertFalse(DeviceEvent(DeviceEventKind.BATTERY_BELOW, percent = 19).matches(battery))
        assertTrue(DeviceEvent(DeviceEventKind.BATTERY_BELOW, previousPercent = 20, percent = 19).matches(battery))
        assertFalse(DeviceEvent(DeviceEventKind.BATTERY_BELOW, previousPercent = 19, percent = 18).matches(battery))
    }

    @Test fun debounceIsPerTriggerAndKeepsWorkingWhenClockDoesNotStartAtZero() {
        val debounce = EventDebounce()
        assertTrue(debounce.accept("wifi", 123))
        assertTrue(debounce.accept("battery", 124))
        assertFalse(debounce.accept("wifi", 30_122))
        assertTrue(debounce.accept("wifi", 30_123))
        assertFalse(debounce.accept("battery", 30_123))
    }

    @Test fun hiddenNeedsItsOwnLockedCapabilityAndBusyPolicyStillApplies() {
        val base = ScheduleRunPolicy.Inputs(agentAvailable = true, locked = true, busy = false,
            desktopRunsWhileLocked = true, target = Target.HIDDEN, manual = false)
        assertEquals(ScheduleRunPolicy.Decision.WAIT_FOR_UNLOCK, ScheduleRunPolicy.decide(base))
        assertEquals(ScheduleRunPolicy.Decision.RUN_ON_DESKTOP, ScheduleRunPolicy.decide(base.copy(hiddenRunsWhileLocked = true)))
        assertEquals(Target.HIDDEN, ScheduleRunPolicy.targetWhileLocked(Target.AUTO, true, desktop = true, hidden = true, default = Target.HIDDEN))
        assertNull(ScheduleRunPolicy.targetWhileLocked(Target.AUTO, true, desktop = true, hidden = false, default = Target.HIDDEN))
        assertEquals(Target.HIDDEN, ScheduleRunPolicy.targetWhileLocked(Target.HIDDEN, true, desktop = false, hidden = true))
        assertEquals(ScheduleRunPolicy.Decision.WAIT_FOR_AGENT, ScheduleRunPolicy.decide(base.copy(hiddenRunsWhileLocked = true, busy = true)))
    }

    @Test fun triggerRoundTripAndWaiverRequireTextSavedInEditor() {
        assertEquals(listOf(wifi, battery), AutomationCodec.decodeEvents(AutomationCodec.encodeEvents(listOf(wifi, battery))))
        val request = wifi.request(Target.PHONE)
        assertEquals(Source.EVENT, request.source)
        assertEquals(Target.PHONE, request.target)
        assertEquals(wifi.instruction, request.waiverText)
        assertFalse(request.interactive)
        assertNull(wifi.copy(savedInUi = false).request(Target.PHONE).waiverText)
    }
}
