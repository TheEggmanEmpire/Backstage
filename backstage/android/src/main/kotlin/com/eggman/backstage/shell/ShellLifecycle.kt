package com.eggman.backstage.shell

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import com.eggman.backstage.agent.api.AgentState
import com.eggman.backstage.agent.api.Target
import com.eggman.backstage.entry.AgentAccess
import com.eggman.backstage.entry.SurfaceScope
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.host.DesktopHost.Presentation
import com.eggman.backstage.ui.hidden.AppScreens
import com.eggman.backstage.ui.settings.SettingsStores
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * "Is Backstage on the phone screen?" for the whole process, and the [ShellPresence] rules applied to the desktop host.
 *
 * Counts this app's started activities on the phone's own display (Display.DEFAULT_DISPLAY): Dextop's
 * activity with the Flutter pages, the start screen (AgentScreenActivity) and short-lived helpers. Activities on the desktop display (Dextop's
 * desktop window, PlasmaDesktopActivity) never count, so ProcessLifecycleOwner (which would see them) is not used.
 * Leaving is confirmed only after [LEAVE_DELAY_MS] without a started activity: switching between the two,
 * the launcher trampoline and configuration changes stop one activity just before another starts.
 * Activities marked [OverThePhone] (the popup's chat panel) are not "the app": they float over whatever the phone shows,
 * so opening or closing them never moves the desktop.
 */
object ShellLifecycle {
    /** Marker: this activity shows over the phone's current app and does not count as Backstage being opened. */
    interface OverThePhone

    private const val TAG = "BackstageShell"
    const val LEAVE_DELAY_MS = 700L
    /** How long after the popup's "Open Backstage" tap the app's arrival still counts as that opening. */
    const val KEEP_ARM_MS = 10_000L
    /** How long a full-screen start may take, with its privilege setup. */
    const val FULL_SCREEN_START_MS = 60_000L

    private val _visible = MutableStateFlow(false)
    /** True while one of this app's activities is visible on the phone display. */
    val visible: StateFlow<Boolean> = _visible

    private val started = HashSet<Int>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    private var registeredHost: DesktopHost? = null
    private var lastPresentation: Presentation = Presentation.NONE
    private var mainScreenOpened = false
    private val leave = Runnable { if (started.isEmpty()) setVisible(false) }

    /** Until when (uptime ms) the next "app visible" keeps the desktop in the background ([openAppKeepingBackground]). */
    @Volatile private var keepArmedUntil = 0L
    private val _keepBackground = MutableStateFlow(false)
    /**
     * True while the app is opened from the popup's "Open Backstage" button and the desktop stays in the background
     * until the chat's player takes it. Ends
     * when the user shows the desktop in the app (or full screen) or leaves the app; leaving then follows the normal
     * pop-out rule.
   */
    val keepBackground: StateFlow<Boolean> = _keepBackground

    // ---- Phone mode: the Phone chip or a task working on the phone keeps DeX in the background ----
    @Volatile private var chip: Target = Target.DESKTOP
    @Volatile private var runningTarget: Target? = null
    private var chipKnown = false
    private var stateFollowed = false
    private var stateJob: kotlinx.coroutines.Job? = null
    private val _phoneMode = MutableStateFlow(false)
    /**
     * True while the app does not use DeX ([ShellPresence.phoneMode]): the current target (chip) is Phone, or the running
     * task works on the phone. The desktop stays in the background; the chat hides its player; the popup does not pop out.
   */
    val phoneMode: StateFlow<Boolean> = _phoneMode

    /** A chip is picked (in-app chat, popup chat, Settings' default target: [com.eggman.backstage.entry.CurrentTarget]). */
    fun onTargetChosen(target: Target) {
        runCatching {
            main.post {
                chipKnown = true
                if (chip != target) {
                    chip = target
                    updatePhoneMode(ShellPresence.Cause.CHIP)
                }
            }
        }
    }

    private fun onAgentState(state: AgentState) {
        val now = ShellPresence.runningTarget(state.current)
        main.post {
            if (now == runningTarget) return@post
            runningTarget = now
            updatePhoneMode(if (now == null) ShellPresence.Cause.TASK_ENDED else ShellPresence.Cause.TASK_TARGET)
        }
    }

    /** Main thread. Applies [ShellPresence.onPhoneModeChanged] when phone mode switches. */
    private fun updatePhoneMode(cause: ShellPresence.Cause) {
        val on = ShellPresence.phoneMode(chip, runningTarget)
        if (on == _phoneMode.value) return
        _phoneMode.value = on
        if (on) { keepArmedUntil = 0L; _keepBackground.value = false }
        app?.let { runCatching { com.eggman.backstage.notify.SessionNotification.render(it) } }
        if ((runningTarget ?: chip) == Target.HIDDEN) return
        val host = AgentAccess.host() ?: return
        val context = app ?: return
        val settings = runCatching { SettingsStores.get(context) }.getOrNull() ?: return
        val presentation = runCatching { if (host.sessionActive()) host.presentation() else Presentation.NONE }
            .getOrDefault(Presentation.NONE)
        apply(
            ShellPresence.onPhoneModeChanged(presentation, on, cause, _visible.value, settings.popOutOnLeave, sheet),
            "phone_mode_${if (on) "on" else "off"}",
        )
    }

    // ---- The chat sheet: the bubble's chat shows the DeX popup next to it ----
    /** The chat sheet on screen (main thread), and where it shows notices ("DeX desktop not started: …"). */
    private var sheet = ShellPresence.Sheet.NONE
    private var sheetNotice: ((String) -> Unit)? = null

    /** The chat sheet started (bubble or popup chat); [notice] shows a line in it. Main thread. */
    fun onSheetShown(fromBubble: Boolean, notice: (String) -> Unit) {
        sheet = if (fromBubble) ShellPresence.Sheet.BUBBLE else ShellPresence.Sheet.POPUP
        sheetNotice = notice
    }

    /** The chat sheet stopped. Main thread. */
    fun onSheetHidden() {
        sheet = ShellPresence.Sheet.NONE
        sheetNotice = null
    }

    /**
     * The user opened the bubble's chat ([ShellPresence.onBubbleChatOpened]): with a DeX/Auto target the desktop shows as
     * the popup (brought up from the background, or started); with the Phone target nothing happens. Returns the line
     * the sheet shows when DeX cannot come, or null. Main thread.
   */
    fun onBubbleChatOpened(context: Context, peek: Boolean, notice: (String) -> Unit = {}): String? {
        if (!SettingsStores.get(context).onboardingDone) return null
        val host = AgentAccess.host() ?: return null
        val target = runCatching { SettingsStores.get(context).defaultTarget }.getOrDefault(chip)
        if ((runningTarget ?: target) == Target.HIDDEN) return null
        val presentation = runCatching { if (host.sessionActive()) host.presentation() else Presentation.NONE }
            .getOrDefault(Presentation.NONE)
        val opening = ShellPresence.onBubbleChatOpened(
            presentation,
            phoneMode = ShellPresence.phoneMode(target, runningTarget),
            peek = peek,
            canStart = runCatching { host.privilegedAvailable() }.getOrDefault(false),
            locked = com.eggman.backstage.notify.SessionNotification.deviceLocked(context),
            startBlocked = com.eggman.backstage.agent.SessionStop.autoStartBlocked(),
        )
        apply(opening.decision, "bubble_chat", notice)
        return opening.notice
    }

    /** The user showed the desktop in the app themselves ("Show it here"). */
    @Volatile private var fullScreenUntil = 0L

    /** The user asks for the full-screen desktop: it opens like that also while the agent's target is the phone. */
    fun expectFullScreen() { fullScreenUntil = android.os.SystemClock.uptimeMillis() + FULL_SCREEN_START_MS }

    fun clearKeepBackground() { keepArmedUntil = 0L; _keepBackground.value = false }

    /**
     * The popup's "Open Backstage" button (registered by the glue): the desktop goes to the background and Backstage's
     * start screen opens on the phone. Started from the accessibility service (whose overlay is just tapped), so Android allows
     * the activity start from the background.
   */
    fun openAppKeepingBackground(context: Context): Boolean {
        keepArmedUntil = android.os.SystemClock.uptimeMillis() + KEEP_ARM_MS
        AgentAccess.host()?.let { host ->
            SurfaceScope.launch { runCatching { if (host.sessionActive()) host.setPresentation(Presentation.HIDDEN) } }
        }
        return openApp(context)
    }

    /** Opens Backstage on the phone from one of its floating windows. */
    fun openApp(context: Context): Boolean {
        val starter: Context = runCatching { com.eggman.backstage.a11y.AgentAccessibility.instance?.service }.getOrNull() ?: context
        val launch = starter.packageManager.getLaunchIntentForPackage(starter.packageName)
            ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: return false
        val options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        return runCatching { starter.startActivity(launch, options.toBundle()) }
            .onFailure { Log.w(TAG, "opening Backstage from the popup failed", it) }.isSuccess
    }

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (!countsAsApp(activity)) return
            started += System.identityHashCode(activity)
            main.removeCallbacks(leave)
            setVisible(true)
        }

        override fun onActivityStopped(activity: Activity) {
            if (!started.remove(System.identityHashCode(activity)) || started.isNotEmpty()) return
            main.removeCallbacks(leave)
            main.postDelayed(leave, LEAVE_DELAY_MS)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (started.remove(System.identityHashCode(activity)) && started.isEmpty()) {
                main.removeCallbacks(leave)
                main.postDelayed(leave, LEAVE_DELAY_MS)
            }
        }
    }

    private val hostListener = object : DesktopHost.Listener {
        override fun onDesktopChanged(geometry: DesktopHost.Geometry?, presentation: Presentation) {
            val now = if (geometry == null) Presentation.NONE else presentation
            val previous = lastPresentation
            lastPresentation = now
            // Shown in the app or full screen by the user: the one-shot background rule is over.
            if (now == Presentation.IN_APP || now == Presentation.FULL) { keepArmedUntil = 0L; _keepBackground.value = false }
            if (previous == Presentation.NONE && now != Presentation.NONE) {
                val asked = now == Presentation.FULL && android.os.SystemClock.uptimeMillis() < fullScreenUntil
                fullScreenUntil = 0L
                if (!asked) apply(ShellPresence.onSessionStarted(now, _visible.value, _phoneMode.value), "session_started")
            }
        }
    }

    /** Tests: forget the Application and host of an earlier test (Robolectric keeps this object across tests). */
    @Synchronized
    internal fun resetForTests() {
        (app as? Application)?.unregisterActivityLifecycleCallbacks(callbacks)
        app?.unregisterComponentCallbacks(screenWatch)
        app = null
        registeredHost?.removeListener(hostListener)
        registeredHost = null
        started.clear()
        main.removeCallbacks(leave)
        _visible.value = false
        mainScreenOpened = false
        lastPresentation = Presentation.NONE
        keepArmedUntil = 0L
        fullScreenUntil = 0L
        _keepBackground.value = false
        chip = Target.DESKTOP
        appScreenPopup = null
        runningTarget = null
        chipKnown = false
        _phoneMode.value = false
        sheet = ShellPresence.Sheet.NONE
        sheetNotice = null
        // Follow the next test's controller, not the first one's.
        stateJob?.cancel()
        stateJob = null
        stateFollowed = false
    }

    /** Folding and unfolding show which built-in screens there are. */
    private val screenWatch = object : android.content.ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) { app?.let(::noteScreens) }
        @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
    }

    private fun noteScreens(context: Context) {
        SurfaceScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { com.eggman.backstage.host.DeviceScreens.refresh(context) } }
    }

    /** Process start (SurfacesInitProvider). Idempotent. */
    @Synchronized
    fun start(context: Context) {
        val application = context.applicationContext as? Application ?: return
        if (app == null) {
            app = application
            application.registerActivityLifecycleCallbacks(callbacks)
            noteScreens(application)
            application.registerComponentCallbacks(screenWatch)
        }
        if (!chipKnown) {
            chip = runCatching { SettingsStores.get(application).defaultTarget }.getOrDefault(Target.DESKTOP)
            _phoneMode.value = ShellPresence.phoneMode(chip, runningTarget)
        }
        if (!stateFollowed) {
            stateFollowed = true
            stateJob = SurfaceScope.launch {
                while (AgentAccess.controller() == null) delay(500)
                AgentAccess.state().collect(::onAgentState)
            }
        }
        val host = AgentAccess.host() ?: return
        if (registeredHost === host) return
        registeredHost = host
        lastPresentation = runCatching { if (host.sessionActive()) host.presentation() else Presentation.NONE }
            .getOrDefault(Presentation.NONE)
        host.addListener(hostListener)
    }

    /** Started activities that make Backstage "visible": this app's own screens on the phone display. */
    fun countsAsApp(activity: Activity): Boolean = activity !is OverThePhone && onPhoneDisplay(activity)

    private fun onPhoneDisplay(activity: Activity): Boolean =
        runCatching { activity.display?.displayId ?: Display.DEFAULT_DISPLAY }.getOrDefault(Display.DEFAULT_DISPLAY) ==
            Display.DEFAULT_DISPLAY

    /** The per-app screen that popped out by itself: it goes back into the app when the user returns. */
    private var appScreenPopup: String? = null

    private fun setVisible(value: Boolean) {
        if (_visible.value == value) return
        _visible.value = value
        if (!value) mainScreenOpened = false
        val context = app ?: return
        val host = AgentAccess.host() ?: return
        val settings = runCatching { SettingsStores.get(context) }.getOrNull() ?: return
        if (value) appScreenPopup?.let(AppScreens::popInByItself).also { appScreenPopup = null }
        else appScreenPopup = ShellPresence.appScreenToPopOut(runningTarget ?: chip, settings.popOutOnLeave, AppScreens.owners(), AppScreens.shown())
            ?.also { AppScreens.popOutByItself(context, it) }
        val presentation = runCatching { if (host.sessionActive()) host.presentation() else Presentation.NONE }
            .getOrDefault(Presentation.NONE)
        val decision = if (value) {
            if (android.os.SystemClock.uptimeMillis() < keepArmedUntil) { keepArmedUntil = 0L; _keepBackground.value = true }
            ShellPresence.onAppVisible(presentation, startOnOpen = false, canStart = false,
                keepBackground = _keepBackground.value, phoneMode = _phoneMode.value)
        } else {
            _keepBackground.value = false
            ShellPresence.onAppLeft(presentation, settings.popOutOnLeave, phoneMode = _phoneMode.value)
        }
        apply(decision, if (value) "app_visible" else "app_left")
    }

    /** Main thread, after the resumed start screen is shown. */
    fun onMainScreenShown(activity: Activity) {
        if (mainScreenOpened || !_visible.value || !countsAsApp(activity)) return
        val settings = SettingsStores.get(activity)
        if (!settings.onboardingDone) return
        val host = AgentAccess.host() ?: return
        mainScreenOpened = true
        val presentation = runCatching { if (host.sessionActive()) host.presentation() else Presentation.NONE }
            .getOrDefault(Presentation.NONE)
        apply(ShellPresence.onAppVisible(presentation, settings.startDesktopOnOpen, canStart = true,
            keepBackground = _keepBackground.value, phoneMode = _phoneMode.value), "main_screen_visible")
    }

    private fun apply(decision: ShellPresence.Decision, reason: String, notice: ((String) -> Unit)? = sheetNotice) {
        val host = AgentAccess.host() ?: return
        when (decision) {
            ShellPresence.Decision.Nothing -> Unit
            // Off the main thread: the host waits for MirrorService (main thread) to apply it.
            is ShellPresence.Decision.Present -> SurfaceScope.launch {
                val ok = runCatching { host.sessionActive() && host.setPresentation(decision.presentation) }.getOrDefault(false)
                Log.i(TAG, "$reason: desktop -> ${decision.presentation} applied=$ok")
            }
            ShellPresence.Decision.StartInApp -> SurfaceScope.launch {
                if (app?.let { SettingsStores.get(it).onboardingDone } != true) return@launch
                if (!runCatching { host.privilegedAvailable() }.getOrDefault(false) || host.sessionActive()) return@launch
                // The chat's player takes the session while it is visible.
                val geometry = runCatching { host.startDesktop(Presentation.HIDDEN) }.getOrNull()
                Log.i(TAG, "$reason: desktop start for the app preview -> ${geometry != null}")
            }
            ShellPresence.Decision.StartMini -> {
                val context = app?.takeIf { SettingsStores.get(it).onboardingDone } ?: return
                val locked = com.eggman.backstage.notify.SessionNotification.deviceLocked(context)
                val privileged = runCatching { host.privilegedAvailable() }.getOrDefault(false)
                when {
                    com.eggman.backstage.agent.SessionStop.autoStartBlocked() -> Unit
                    locked -> notice?.invoke(ShellPresence.SHEET_LOCKED)
                    !privileged -> notice?.invoke(ShellPresence.SHEET_NO_ACCESS)
                    else -> SurfaceScope.launch {
                        if (host.sessionActive()) return@launch
                        val geometry = runCatching { host.startDesktop(Presentation.MINI) }.getOrNull()
                        Log.i(TAG, "$reason: desktop start as the popup -> ${geometry != null}")
                        if (geometry == null) main.post { notice?.invoke(ShellPresence.SHEET_START_FAILED) }
                        else if (runCatching { com.eggman.backstage.data.Settings(context).mayAutoEnableAccessibility }.getOrDefault(false)) {
                            // Dextop may rewrite the accessibility list while starting (as for the agent's own starts).
                            com.eggman.backstage.a11y.AccessibilityAutoEnable.reassertSoon(context, delayMs = 600)
                        }
                    }
                }
            }
        }
    }
}
