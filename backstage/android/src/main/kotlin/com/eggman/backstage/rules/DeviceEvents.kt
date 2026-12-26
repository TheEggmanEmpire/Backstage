package com.eggman.backstage.rules

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.eggman.backstage.agent.AgentService
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.notify.Notifications
import com.eggman.backstage.schedule.ScheduleRunPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

object DeviceEvents {
    private val _monitoring = MutableStateFlow(false)
    val monitoring = _monitoring.asStateFlow()
    private val _problem = MutableStateFlow<String?>(null)
    val problem = _problem.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private var watcher: Watcher? = null
    private val debounce = EventDebounce()
    private val waiting = linkedMapOf<String, Pending>()

    private data class Pending(val trigger: DeviceEventTrigger, val until: Long)

    fun install(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != main.looper) {
            main.post { install(app) }
            return
        }
        if (watcher != null) return
        val store = AutomationStore.get(app)
        val instance = Watcher(app, store)
        watcher = instance
        instance.refresh()
        (app as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                // A visible activity can restore monitoring after Android stops the process in the background.
                refresh(app, startService = true)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        SurfaceScope.launch(Dispatchers.Main) { store.changes.collect { instance.refresh() } }
    }

    fun keepAlive(context: Context): Boolean = monitoring.value &&
        AutomationStore.get(context).events().any { it.enabled && AutomationAccess.eventProblem(context, it) == null }

    fun refresh(context: Context, startService: Boolean = false) {
        val app = context.applicationContext
        if (Looper.myLooper() != main.looper) {
            main.post { refresh(app, startService) }
            return
        }
        install(app)
        watcher?.refresh()
        if (startService && keepAlive(app)) AgentService.refresh(app)
    }

    fun test(context: Context, trigger: DeviceEventTrigger): String = run(context.applicationContext, trigger, manual = true)

    internal fun startPending(context: Context, token: String): String {
        val app = context.applicationContext
        Notifications.cancelAutomation(app, token)
        val pending = waiting.remove(token) ?: return "This event has expired."
        val current = AutomationStore.get(app).events().firstOrNull { it.id == pending.trigger.id }
        if (current != pending.trigger || !current.enabled || SystemClock.elapsedRealtime() >= pending.until) {
            return "This event has expired or changed."
        }
        return run(app, current, manual = true)
    }

    private fun run(app: Context, trigger: DeviceEventTrigger, manual: Boolean): String {
        val store = AutomationStore.get(app)
        AutomationAccess.eventProblem(app, trigger)?.let { return it }
        val locked = app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        val controller = AgentAccess.controller()
        val input = ScheduleRunPolicy.Inputs(
            agentAvailable = controller != null, locked = locked, busy = controller?.state?.value?.busy == true,
            desktopRunsWhileLocked = ScheduleRunPolicy.desktopAvailableWhileLocked(app), target = trigger.target,
            manual = manual && !locked, hiddenRunsWhileLocked = ScheduleRunPolicy.hiddenAvailableWhileLocked(),
        )
        val decision = ScheduleRunPolicy.decide(input)
        val at = System.currentTimeMillis()
        fun record(status: String) = store.record(trigger.id, event = true, AutomationStore.Run(at, status))
        return when (decision) {
            ScheduleRunPolicy.Decision.UNAVAILABLE -> "Agent unavailable. Finish setup in Backstage.".also { record(it) }
            ScheduleRunPolicy.Decision.WAIT_FOR_UNLOCK, ScheduleRunPolicy.Decision.WAIT_FOR_AGENT -> {
                val reason = if (decision == ScheduleRunPolicy.Decision.WAIT_FOR_UNLOCK) {
                    "Unlock your phone, then press Start."
                } else "The agent is busy. Press Start when it is ready."
                waiting.entries.firstOrNull { it.value.trigger.id == trigger.id }?.key?.let {
                    waiting.remove(it)
                    Notifications.cancelAutomation(app, it)
                }
                val token = UUID.randomUUID().toString()
                val until = SystemClock.elapsedRealtime() + 600_000
                if (Notifications.eventWaiting(app, token, trigger.name, reason)) {
                    waiting[token] = Pending(trigger, until)
                    main.postDelayed({ waiting.remove(token) }, 600_000)
                    record(reason)
                    reason
                } else "Needs permission to show a waiting notification.".also { record(it) }
            }
            ScheduleRunPolicy.Decision.RUN, ScheduleRunPolicy.Decision.RUN_ON_DESKTOP -> {
                val target = if (decision == ScheduleRunPolicy.Decision.RUN_ON_DESKTOP && trigger.target != Target.HIDDEN)
                    Target.DESKTOP else trigger.target
                val handle = runCatching { AgentAccess.submit(trigger.request(target)) }.getOrNull()
                    ?: return "Agent unavailable.".also { record(it) }
                record(if (input.busy) "Queued" else "Running")
                SurfaceScope.launch { record(handle.await().status.name) }
                if (input.busy) "Queued behind the current task." else "Started."
            }
        }
    }

    private class Watcher(private val app: Context, private val store: AutomationStore) {
        private val networkManager = app.getSystemService(ConnectivityManager::class.java)
        private var networkCallback: ConnectivityManager.NetworkCallback? = null
        private var receiver: BroadcastReceiver? = null
        private var bluetoothReceiver: BroadcastReceiver? = null
        private var needsSsid = false
        private var battery: Int? = null
        private var charging: Boolean? = null

        fun refresh() {
            val events = store.events().filter { it.enabled && AutomationAccess.eventProblem(app, it) == null }
            waiting.entries.removeAll { (token, pending) ->
                (pending.trigger !in events).also { if (it) Notifications.cancelAutomation(app, token) }
            }
            val power = events.any { !it.kind.wifi && !it.kind.bluetooth }
            val bluetooth = events.any { it.kind.bluetooth }
            val wifi = events.any { it.kind.wifi }
            val ssid = events.any { it.kind.wifi && it.device.isNotBlank() }
            val previouslyOn = _monitoring.value
            if (!power) {
                receiver?.let { app.unregisterReceiver(it) }
                receiver = null
            }
            if (!bluetooth) {
                bluetoothReceiver?.let { app.unregisterReceiver(it) }
                bluetoothReceiver = null
            }
            if (!wifi || needsSsid != ssid) {
                networkCallback?.let { networkManager?.unregisterNetworkCallback(it) }
                networkCallback = null
            }
            if (power && receiver == null) receiver = runCatching { registerPower() }.getOrNull()
            if (bluetooth && bluetoothReceiver == null) bluetoothReceiver = runCatching { registerBluetooth() }.getOrNull()
            if (wifi && networkCallback == null) networkCallback = runCatching { registerWifi(ssid) }.getOrNull()
            _problem.value = when {
                power && receiver == null -> "Android could not start monitoring charging and battery level."
                bluetooth && bluetoothReceiver == null -> "Android could not start monitoring Bluetooth devices."
                wifi && networkCallback == null -> "Android could not start monitoring Wi-Fi networks."
                else -> null
            }
            _monitoring.value = receiver != null || bluetoothReceiver != null || networkCallback != null
            if (previouslyOn && !_monitoring.value) AgentService.refresh(app)
        }

        private fun emit(event: DeviceEvent) {
            val now = SystemClock.elapsedRealtime()
            store.events().filter { it.enabled && event.matches(it) && AutomationAccess.eventProblem(app, it) == null }
                .filter { debounce.accept(it.id, now) }.forEach { run(app, it, manual = false) }
        }

        private fun registerPower(): BroadcastReceiver {
            battery = null
            charging = null
            val power = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != Intent.ACTION_BATTERY_CHANGED) return
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    val oldBattery = battery
                    if (level >= 0 && scale > 0) {
                        battery = 100 * level / scale
                        emit(DeviceEvent(DeviceEventKind.BATTERY_BELOW, previousPercent = oldBattery, percent = battery))
                    }
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
                    if (plugged < 0) return
                    val nowCharging = plugged != 0
                    val wasCharging = charging
                    charging = nowCharging
                    if (wasCharging != null && wasCharging != nowCharging) {
                        emit(DeviceEvent(if (nowCharging) DeviceEventKind.CHARGING_STARTED else DeviceEventKind.CHARGING_STOPPED))
                    }
                }
            }
            app.registerReceiver(power, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
            return power
        }

        private fun registerBluetooth(): BroadcastReceiver {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val kind = when (intent.action) {
                        BluetoothDevice.ACTION_ACL_CONNECTED -> DeviceEventKind.BLUETOOTH_CONNECTED
                        BluetoothDevice.ACTION_ACL_DISCONNECTED -> DeviceEventKind.BLUETOOTH_DISCONNECTED
                        else -> return
                    }
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                    emit(DeviceEvent(kind, device = device.address))
                }
            }
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            // Bluetooth runs outside the system UID. Its ACL broadcasts are protected by the platform.
            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            return receiver
        }

        private fun registerWifi(includeSsid: Boolean): ConnectivityManager.NetworkCallback {
            val manager = checkNotNull(networkManager)
            val present = linkedMapOf<Network, String?>()
            val initial = manager.allNetworks.filter { network ->
                manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }.toMutableSet()
            val flags = if (includeSsid) ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO else 0
            val callback = object : ConnectivityManager.NetworkCallback(flags) {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (networkCallback !== this) return
                    val reportedSsid = (capabilities.transportInfo as? WifiInfo)?.ssid?.removeSurrounding("\"")
                        ?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
                    val known = present.containsKey(network)
                    val ssid = reportedSsid ?: present[network]
                    val old = present.put(network, ssid)
                    if (initial.remove(network)) return
                    if (!known || old != ssid) {
                        if (old != null && old != ssid) emit(DeviceEvent(DeviceEventKind.WIFI_DISCONNECTED, old, namedOnly = true))
                        emit(DeviceEvent(DeviceEventKind.WIFI_CONNECTED, ssid, namedOnly = known))
                    }
                }

                override fun onLost(network: Network) {
                    if (networkCallback !== this) return
                    initial.remove(network)
                    if (present.containsKey(network)) emit(DeviceEvent(DeviceEventKind.WIFI_DISCONNECTED, present.remove(network)))
                }
            }
            manager.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback, main)
            needsSsid = includeSsid
            return callback
        }
    }
}

class AutomationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.data?.lastPathSegment ?: return
        val action = RuleAction.entries.firstOrNull { it.name == intent.action && it != RuleAction.TICK } ?: return
        if (action == RuleAction.START && context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return
        AutomationRules.current?.action(token, action)
    }
}

class EventStartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val message = intent.data?.lastPathSegment?.let { DeviceEvents.startPending(this, it) } ?: "This event has expired."
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
