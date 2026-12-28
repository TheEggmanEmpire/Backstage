package moe.n4tsu.dextop

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import com.eggman.backstage.exec.DesktopKeyPolicy
import com.eggman.backstage.host.AppScreenSize
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.host.DeviceScreens
import com.eggman.backstage.host.DesktopHostExtras
import com.eggman.backstage.host.DesktopInputMath
import com.eggman.backstage.host.DesktopTask
import com.eggman.backstage.host.DesktopTaskPolicy
import com.eggman.backstage.host.DesktopTyping
import com.eggman.backstage.host.HiddenInputLane
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.HiddenLaunch
import com.eggman.backstage.host.HiddenScreenPolicy
import com.eggman.backstage.host.PlayerFit
import com.eggman.backstage.host.PreviewHealth
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.n4tsu.dextop.plasma.TaskBridge

internal class BackstageHiddenScreens(
    private val context: Context,
    private val host: DesktopHost,
    private val privileged: () -> Boolean,
    private val runWhileLocked: () -> Boolean,
    private val taskBridge: TaskBridge,
    private val taskView: (moe.n4tsu.dextop.plasma.TaskSnapshot) -> DesktopTask,
    private val inject: (InputEvent, Int, () -> Boolean) -> Boolean,
    /** Gives the focus back to the app in front on the phone. */
    private val returnFocus: () -> Unit,
) : HiddenScreenHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val active = ConcurrentHashMap<String, Screen>()
    private val launches = ConcurrentHashMap.newKeySet<String>()
    private val lifecycle = Mutex()
    private val opened = Channel<Unit>(Channel.CONFLATED)
    private val frameThread by lazy { HandlerThread("Backstage-hidden-frames").apply { start() } }
    private val frameHandler by lazy { Handler(frameThread.looper) }
    private val platform by lazy { HiddenDisplayPlatform() }
    private val power = HiddenDisplayPower(host)
    /** Replaced displays Android has not removed yet. */
    private val retired = java.util.concurrent.CopyOnWriteArrayList<Backing>()
    /** Every display this process created: none of them is a leftover of an earlier one. */
    private val ownNames = ConcurrentHashMap.newKeySet<String>()
    /** Names of user screens are never used twice, so nothing that still refers to a closed screen reaches a later one. */
    private val usedOwners = mutableSetOf<String>()
    private val memory by lazy { context.getSharedPreferences("hidden_screens", Context.MODE_PRIVATE) }

    /** The kind of display that has shown an app on this system version, or null. */
    private var provenKind: HiddenScreenPolicy.Kind?
        get() = memory.getString(Build.FINGERPRINT, null)?.let { name -> HiddenScreenPolicy.Kind.entries.firstOrNull { it.name == name } }
        set(value) = memory.edit().clear().apply { value?.let { putString(Build.FINGERPRINT, it.name) } }.apply()
    private val prefix = "${context.packageName}:Hidden:"
    /**
     * Windows seen on the phone while per-app screens are open. Android may move one to a per-app screen by itself, for
     * example when an app there opens a link for another app: it is the user's and goes back.
     */
    private val phoneTasks = ConcurrentHashMap.newKeySet<Int>()
    private val ownPackages = setOf(context.packageName)

    /** Clears what an earlier process left, then watches the open screens; idle while there are none. */
    fun start() {
        if (BuildConfig.DISTRIBUTION_CHANNEL == "play") return
        scope.launch {
            var recover = true
            while (true) {
                val hasAccess = runCatching(privileged).getOrDefault(false)
                if (hasAccess && recover) {
                    recover = !lifecycle.withLock { clearOrphans() }
                }
                val lockedAllowed = runCatching(runWhileLocked).getOrDefault(false)
                if (hasAccess && active.isNotEmpty()) rawTasks(Display.DEFAULT_DISPLAY)?.forEach { phoneTasks += it.taskId }
                for (screen in active.values) {
                    // A screen that is busy closing or launching never holds up the others.
                    if (screen.upkeep?.isActive == true) continue
                    screen.upkeep = scope.launch {
                        if (!hasAccess || !screen.valid() || screen.closing || (screen.runsWhileLocked && !lockedAllowed))
                            screen.close()
                        else {
                            screen.findLoans()
                            screen.keepAwake()
                        }
                    }
                }
                for (old in retired) if (release(old)) retired.remove(old)
                when {
                    active.isNotEmpty() || retired.isNotEmpty() -> delay(1_000)
                    recover -> withTimeoutOrNull(if (hasAccess) 5_000L else 30_000L) { opened.receive() }
                    else -> opened.receive()
                }
            }
        }
    }

    private fun phoneLocked(): Boolean = keyguard.isKeyguardLocked ||
        displays.getDisplay(Display.DEFAULT_DISPLAY)?.state != Display.STATE_ON

    override fun hiddenScreenProblem(): String? = when {
        BuildConfig.DISTRIBUTION_CHANNEL == "play" -> "Per-app screens are unavailable in this build."
        Build.VERSION.SDK_INT < HiddenScreenPolicy.MIN_SDK -> "Per-app screens need Android 14 or later."
        !host.privilegedAvailable() -> "Connect privileged access to use a per-app screen."
        phoneLocked() && !runWhileLocked() -> "Unlock the phone to use a per-app screen."
        else -> null
    }

    override suspend fun openHiddenScreen(owner: String): HiddenScreen =
        // An open screen is handed out at once: work on it never waits for another display being created.
        active[owner]?.takeIf { it.operationProblem() == null } ?: createHiddenScreen(owner)

    override suspend fun openUserScreen(): HiddenScreen = createHiddenScreen(null)

    /** [requested] names the owner; null creates one more screen of the user under a free name. */
    private suspend fun createHiddenScreen(requested: String?): HiddenScreen = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            hiddenScreenProblem()?.let(::error)
            val owner = requested ?: HiddenScreenHost.nextUserOwner(usedOwners).also { usedOwners += it }
            active[owner]?.let {
                it.operationProblem()?.let(::error)
                return@withLock it
            }
            check(active.size < HiddenScreenHost.MAX_SCREENS) { "All ${HiddenScreenHost.MAX_SCREENS} per-app screens are in use. Close one first." }
            Screen(owner, createDisplay(emptySet())).also { screen ->
                active[owner] = screen
                opened.trySend(Unit)
                screen.keepAwake(force = true)
            }
        }
    }

    /** One created display with the surface it draws on. */
    private class Backing(
        val name: String,
        val geometry: DesktopHost.Geometry,
        val kind: HiddenScreenPolicy.Kind,
        val flags: Int,
        val handle: HiddenDisplayPlatform.Handle,
        val sink: HiddenFrameSink,
    ) {
        val runsWhileLocked = BackstageDisplayFlags.runsWhileLocked(flags)
        val quiet = HiddenScreenPolicy.quiet(flags)
        val ownPower = HiddenScreenPolicy.ownPower(flags)
        /** Switched off while its apps must not run. */
        @Volatile var off = false
    }

    /** Removes [backing]'s display with its apps; its surface goes only after the display. */
    private fun release(backing: Backing): Boolean {
        fun gone() = displays.getDisplay(backing.geometry.displayId)?.name != backing.name
        if (!gone() && !(privileged() && backing.handle.release()) && !backing.handle.releaseDirectly()) return false
        repeat(10) { if (!gone()) SystemClock.sleep(50) }
        return gone().also { if (it) backing.sink.close() }
    }

    /** Creates the first display Android accepts, leaving out the kinds in [except]; sized like [like] or as the settings say. */
    @Suppress("DEPRECATION")
    private fun createDisplay(except: Set<HiddenScreenPolicy.Kind>, like: DesktopHost.Geometry? = null): Backing {
        val metrics = DisplayMetrics()
        checkNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY)) { "The phone display is unavailable." }.getRealMetrics(metrics)
        val settings = com.eggman.backstage.data.Settings(context)
        val size = settings.appScreenSize
        fun phoneSized() = HiddenScreenPolicy.geometry(-1, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        val geometry = like?.copy(displayId = -1) ?: when (size) {
            AppScreenSize.PHONE -> phoneSized()
            AppScreenSize.INNER_SCREEN, AppScreenSize.MIDDLE_SCREEN, AppScreenSize.OUTER_SCREEN ->
                DeviceScreens.choices(context)[size]?.let { HiddenScreenPolicy.geometryOf(-1, it) } ?: phoneSized()
            AppScreenSize.CUSTOM -> HiddenScreenPolicy.geometryOf(-1, settings.appScreenWidthDp, settings.appScreenHeightDp, metrics.densityDpi)
            else -> HiddenScreenPolicy.geometryOf(-1, size.widthDp, size.heightDp, metrics.densityDpi)
        }
        val name = prefix + UUID.randomUUID()
        val service = checkNotNull(host.systemService("display", HiddenDisplayPlatform.INTERFACE)) {
            "The privileged display service is unavailable."
        }
        val sink = HiddenFrameSink(geometry.width, geometry.height, frameHandler)
        ownNames += name
        try {
            for ((kind, flags) in HiddenScreenPolicy.rungs(Build.VERSION.SDK_INT, runWhileLocked(), provenKind, except)) {
                val handle = runCatching { platform.open(service, name, sink.surface, geometry, flags) }
                    .onFailure { Log.w(TAG, "Hidden display flags 0x${flags.toString(16)} refused", it) }
                    .getOrNull() ?: continue
                var display = displays.getDisplay(handle.id)
                repeat(25) {
                    if (display == null) {
                        SystemClock.sleep(20)
                        display = displays.getDisplay(handle.id)
                    }
                }
                val published = display
                val actualFlags = published?.flags ?: 0
                val effective = BackstageDisplayFlags.effective(flags, actualFlags)
                val supported = published != null && published.name == name &&
                    actualFlags and (BackstageDisplayFlags.DISPLAY_TRUSTED or Display.FLAG_PRIVATE) ==
                        BackstageDisplayFlags.DISPLAY_TRUSTED &&
                    effective == flags && runCatching { platform.destroysContent(published) }.getOrDefault(false) &&
                    (!phoneLocked() || BackstageDisplayFlags.runsWhileLocked(effective))
                if (!supported) {
                    check(handle.release()) { "The platform failed to release a refused hidden display." }
                    continue
                }
                if (!platform.hideIme(host, handle.id)) Log.w(TAG, "Hidden display ${handle.id}: the platform kept its keyboard policy")
                Log.i(TAG, "Hidden display ${handle.id} created: $kind 0x${flags.toString(16)}")
                return Backing(name, geometry.copy(displayId = handle.id), kind, effective, handle, sink)
            }
            error(if (phoneLocked()) "This device could not keep a per-app screen running while locked."
                  else "The platform refused to create a trusted per-app screen that safely removes its apps.")
        } catch (failure: Exception) {
            sink.close()
            throw failure
        }
    }

    override fun hiddenScreens(): List<HiddenScreen> = active.values.sortedBy { it.displayId }.filter { it.open }

    override suspend fun closeHiddenScreens() {
        val screens = lifecycle.withLock { active.values.filterNot { HiddenScreenHost.isUsers(it.owner) } }
        coroutineScope { screens.map { async { it.close() } }.awaitAll() }
    }

    private fun rawTasks(displayId: Int) = runCatching { taskBridge.tasks(displayId) }
        .onFailure { Log.w(TAG, "Cannot list tasks on display $displayId", it) }.getOrNull()

    private fun clearOrphans(): Boolean {
        var cleared = true
        for (display in displays.displays.filter { it.displayId > 0 && it.name.startsWith(prefix) }) {
            if (display.name in ownNames) continue
            // The original owner callback is process-bound. Android releases its display on binder death.
            val tasks = rawTasks(display.displayId)
            if (tasks == null || tasks.isNotEmpty()) cleared = false
            tasks?.forEach { taskBridge.close(it) }
        }
        return cleared
    }

    private inner class Screen(override val owner: String, first: Backing) : HiddenScreen {
        /** Replaced when the first launch shows that this kind of display draws nothing here. */
        @Volatile private var backing = first
        override val displayId get() = backing.geometry.displayId
        override val width get() = backing.geometry.width
        override val height get() = backing.geometry.height
        override val densityDpi get() = backing.geometry.densityDpi
        override val runsWhileLocked get() = backing.runsWhileLocked
        override val frameSerial get() = backing.sink.serial
        private val quiet get() = backing.quiet
        private val lane = HiddenInputLane()
        private val taskLock = Any()
        private val awakeLock = Any()
        private var awake: AutoCloseable? = null
        private var nextHold = 0L
        private var nextPoke = 0L
        /** Apps that came here from the phone; they go back when this screen closes. */
        private val borrowed = ConcurrentHashMap.newKeySet<Int>()
        /** An app that also has a window on the phone was started, and nobody has looked yet which of them is here. */
        @Volatile private var unresolved = false

        /**
         * A display with its own power group falls asleep by itself, and Android neither starts nor draws apps on a
         * sleeping display. It is woken here and held awake while the phone is in use, or while the user lets it run on
         * a locked phone. [force] wakes it although it reports to be on. False when apps cannot run here now.
         */
        fun keepAwake(force: Boolean = false): Boolean = synchronized(awakeLock) {
            val target = backing
            val id = target.geometry.displayId
            if (!open) return false
            if (phoneLocked() && !(target.runsWhileLocked && runWhileLocked())) {
                suspendDisplay()
                return false
            }
            if (target.off) target.off = !target.handle.show(true, target.sink.surface)
            if (!target.ownPower) return !target.off
            // A display can report to be on while Android still treats it as asleep.
            fun asleep() = displays.getDisplay(id)?.state != Display.STATE_ON || power.interactive(id) == false
            val now = SystemClock.uptimeMillis()
            val asleep = asleep()
            if (force || asleep) power.wake(id)
            if (force || asleep || now >= nextPoke) {
                power.stayAwake(id)
                nextPoke = now + 5_000
            }
            // Acquiring the lock wakes the display too, on versions without a wake call for one display.
            if (asleep || now >= nextHold) holdAwake(id, now)
            if (!asleep) return true
            var waited = 0
            while (waited < 20 && asleep()) { SystemClock.sleep(50); waited++ }
            // Android still drops app starts right after the display has woken.
            if (force) SystemClock.sleep(WAKE_SETTLE_MS)
            !asleep()
        }

        private fun holdAwake(id: Int, now: Long) {
            val extras = host as? DesktopHostExtras
            runCatching { extras?.ensureDesktopWakePermission() }
            val next = extras?.holdDesktopAwake(id, 90_000L)
            if (next != null) {
                awake?.close()
                awake = next
            }
            nextHold = now + if (next != null) 60_000 else 10_000
        }

        /** Call with [awakeLock] held. */
        private fun letSleep() {
            awake?.close()
            awake = null
            nextHold = 0L
            nextPoke = 0L
        }

        /**
         * Stops everything on this display while it must not run. Releasing the hold is not enough: an app can keep a
         * display awake by itself. The display is switched off, which needs no privileged access; a power group that it
         * shares with the phone is never put to sleep. Call with [awakeLock] held.
         */
        private fun suspendDisplay() {
            letSleep()
            val target = backing
            val id = target.geometry.displayId
            if (!valid()) return
            if (!target.off) target.off = target.handle.show(false, target.sink.surface)
            if (target.ownPower && displays.getDisplay(id)?.state == Display.STATE_ON) power.sleep(id)
        }

        /** The watchdog's current work on this screen. */
        @Volatile var upkeep: kotlinx.coroutines.Job? = null
        override val removed: Boolean get() = active[owner] !== this
        private var failedCloses = 0
        @Volatile var closing = false
            private set
        @Volatile override var launchProblem: String? = null
            private set
        @Volatile override var launchNote: String? = null
            private set

        fun valid() = backing.let { it.geometry.displayId > 0 && displays.getDisplay(it.geometry.displayId)?.name == it.name }
        override val open: Boolean get() = !closing && valid()

        override fun operationProblem(): String? = when {
            HiddenLaunch.cancelled -> "The task was stopped."
            !open -> "The per-app screen is closed."
            !privileged() -> "Privileged access was lost."
            phoneLocked() && !(runsWhileLocked && runWhileLocked()) ->
                "Unlock the phone to work on this per-app screen."
            else -> null
        }

        override suspend fun captureFrame(): Bitmap? = captureFrame(Int.MAX_VALUE)

        override suspend fun captureFrame(maxSide: Int): Bitmap? {
            var frame: Bitmap? = null
            try {
                withContext(Dispatchers.IO) {
                    if (operationProblem() == null) frame = backing.sink.frame(maxSide)
                }
                return frame
            } catch (e: CancellationException) {
                frame?.recycle()
                throw e
            }
        }

        private suspend fun input(block: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
            lane.run {
                operationProblem() == null && keepAwake() && block()
            }
        }

        @Volatile private var fingerDown = 0L

        override suspend fun userTouch(displayId: Int, action: Int, x: Float, y: Float): Boolean = input {
            // The picture that was touched may belong to a display that has been replaced meanwhile.
            if (displayId != this.displayId) return@input false
            val point = DesktopInputMath.clampPoint(x, y, width, height) ?: return@input false
            val event = when (action) {
                PlayerFit.DOWN -> MotionEvent.ACTION_DOWN.also { fingerDown = SystemClock.uptimeMillis() }
                PlayerFit.MOVE -> MotionEvent.ACTION_MOVE
                PlayerFit.UP -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_CANCEL
            }
            if (fingerDown == 0L) return@input false
            val sent = BackstageDesktopBridge.touchEvent(fingerDown, SystemClock.uptimeMillis(), event, point.first, point.second) {
                send(it, displayId)
            }
            if (event == MotionEvent.ACTION_UP || event == MotionEvent.ACTION_CANCEL) {
                fingerDown = 0L
                if (!quiet) returnFocus()
            }
            sent
        }

        private fun send(event: InputEvent): Boolean = send(event, displayId)

        private fun send(event: InputEvent, target: Int): Boolean = inject(event, target) {
            target > 0 && target == displayId && active[owner] === this && valid() && privileged() && host.geometry()?.displayId != target
        }

        override suspend fun tap(x: Float, y: Float) = gesture(x, y, x, y, 40L, false)
        override suspend fun longPress(x: Float, y: Float, durationMs: Long) =
            gesture(x, y, x, y, DesktopInputMath.longPressDuration(durationMs), false)
        override suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) =
            gesture(x1, y1, x2, y2, DesktopInputMath.swipeDuration(durationMs), true)

        private suspend fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long, swipe: Boolean) = input {
            val start = DesktopInputMath.clampPoint(x1, y1, width, height) ?: return@input false
            val end = DesktopInputMath.clampPoint(x2, y2, width, height) ?: return@input false
            val down = SystemClock.uptimeMillis()
            var point = start
            var success: Boolean
            var released: Boolean
            try {
                success = touch(down, MotionEvent.ACTION_DOWN, point)
                if (success && swipe) {
                    for (step in DesktopInputMath.swipePlan(start.first, start.second, end.first, end.second, duration, 16)) {
                        delay((down + step.offsetMs - SystemClock.uptimeMillis()).coerceAtLeast(0L))
                        point = step.x to step.y
                        if (!touch(down, MotionEvent.ACTION_MOVE, point)) { success = false; break }
                    }
                } else if (success) delay(duration)
            } finally {
                released = touch(down, MotionEvent.ACTION_UP, point)
            }
            if (!quiet) returnFocus()
            success && released
        }

        private fun touch(down: Long, action: Int, point: Pair<Float, Float>): Boolean =
            BackstageDesktopBridge.touchEvent(down, SystemClock.uptimeMillis(), action, point.first, point.second, ::send)

        override suspend fun key(keyCode: Int, metaState: Int): Boolean = input {
            if (keyCode in forbiddenKeys || metaState and globalModifiers != 0 || DesktopKeyPolicy.refusal(keyCode) != null)
                return@input false
            keys(DesktopInputMath.chordStrokes(keyCode, metaState))
        }

        override suspend fun typeText(text: String): Boolean = input {
            if (!DesktopTyping.keyTypeable(text)) return@input false
            val map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            DesktopInputMath.chunks(text).all { chunk ->
                val events = map.getEvents(chunk.toCharArray()) ?: return@input false
                keys(events.map { DesktopInputMath.KeyStroke(it.action == KeyEvent.ACTION_DOWN, it.keyCode, it.metaState) })
            }
        }

        private suspend fun keys(strokes: List<DesktopInputMath.KeyStroke>): Boolean {
            val pressed = linkedMapOf<Int, Long>()
            var ok = true
            try {
                for (stroke in strokes) {
                    currentCoroutineContext().ensureActive()
                    val now = SystemClock.uptimeMillis()
                    if (stroke.down) {
                        if (operationProblem() != null) return false
                        if (!ok) continue
                        pressed[stroke.keyCode] = now
                        ok = send(keyEvent(now, KeyEvent.ACTION_DOWN, stroke.keyCode, stroke.metaState))
                    } else {
                        val down = pressed.remove(stroke.keyCode) ?: continue
                        ok = send(keyEvent(down, KeyEvent.ACTION_UP, stroke.keyCode, stroke.metaState)) && ok
                    }
                }
            } finally {
                for ((code, down) in pressed.entries.reversed()) send(keyEvent(down, KeyEvent.ACTION_UP, code, 0))
            }
            return ok
        }

        override fun launchRefusal(packageName: String): String? = refusal(packageName,
            context.packageManager.getLaunchIntentForPackage(packageName)?.component?.let(::singleTask) ?: false)

        private fun refusal(packageName: String, singleTask: Boolean): String? {
            operationProblem()?.let { return it }
            val desktop = host.geometry()?.displayId
            val ids = (listOfNotNull(Display.DEFAULT_DISPLAY, desktop) +
                active.values.filter { it.valid() }.map { it.displayId }).distinct().filter { it != displayId }
            return HiddenScreenPolicy.launchRefusal(packageName, displayId, desktop,
                ids.associateWith { id -> rawTasks(id)?.map(taskView) }, singleTask)
        }

        override fun launchPackage(packageName: String): Boolean {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return failLaunch("No launch activity is available for $packageName.")
            return launchIntent(intent)
        }

        override fun launchIntent(intent: Intent): Boolean = synchronized(taskLock) {
            launchProblem = null
            launchNote = null
            operationProblem()?.let { return failLaunch(it) }
            val safe = BackstageDesktopBridge.sanitizeLaunchIntent(intent, context.packageName)
                ?: return failLaunch("This app cannot be launched on a per-app screen.")
            val component = safe.component ?: safe.resolveActivity(context.packageManager)
                ?: return failLaunch("No app can open this on the per-app screen.")
            if (component.packageName in ownPackages || component.packageName == "android")
                return failLaunch("Choose a specific app to open on the per-app screen.")
            if (safe.hasCategory(Intent.CATEGORY_HOME) || safe.hasCategory(Intent.CATEGORY_SECONDARY_HOME))
                return failLaunch("The per-app screen has no launcher. Open the app directly.")
            if (!launches.add(component.packageName)) return failLaunch("This app is already being opened on another per-app screen.")
            try {
                refusal(component.packageName, singleTask(component))?.let { return failLaunch(it) }
                safe.component = component
                safe.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return openHere(safe, component)
            } finally {
                launches.remove(component.packageName)
            }
        }

        /** Starts the app, moving on to other kinds of display while none has shown a picture yet. */
        private fun openHere(safe: Intent, component: android.content.ComponentName): Boolean {
            val tried = mutableSetOf<HiddenScreenPolicy.Kind>()
            val details = mutableListOf<String>()
            // Only a screen that held nothing before this launch is ever rebuilt.
            val empty = rawTasks(displayId)?.none { it.activityType != ACTIVITY_TYPE_HOME } == true
            while (true) {
                val result = start(safe, component)
                tried += backing.kind
                val picture = if (result.opened) picture(result) else Picture.NONE
                details += result.detail + if (result.opened) ", picture $picture" else ""
                val stopped = operationProblem()
                when {
                    picture == Picture.SHOWN -> provenKind = backing.kind
                    result.problem != null -> return failLaunch(result.problem)
                    stopped != null -> return failLaunch(stopped)
                    // Protected apps stay black on every display: on a kind that is known to work that is no fault.
                    // A link that arrived is not sent again.
                    picture == Picture.BLACK && (provenKind == backing.kind || !plain(safe)) -> Unit
                    empty && tried.size < HiddenScreenPolicy.Kind.entries.size -> {
                        val lent = noteLoans()
                        if (returnBorrowed()) {
                            if (replaceDisplay(tried)) continue
                            if (lent) return failLaunch("$NOT_OPENED Details: ${details.joinToString(" | ")}")
                        }
                        if (picture == Picture.NONE) return failLaunch("$NOT_OPENED Details: ${details.joinToString(" | ")}")
                    }
                    picture == Picture.NONE -> return failLaunch("$NOT_OPENED Details: ${details.joinToString(" | ")}")
                }
                noteLoans()
                launchNote = BLACK_NOTE.takeIf { picture == Picture.BLACK }
                if (!quiet) returnFocus()
                return true
            }
        }

        private fun plain(intent: Intent) = intent.data == null && intent.type == null && intent.extras?.isEmpty != false

        /** False when the windows here cannot be listed. */
        fun findLoans(): Boolean {
            val tasks = rawTasks(displayId) ?: return false
            tasks.forEach { if (it.taskId in phoneTasks) borrowed += it.taskId }
            return true
        }

        /** Registers windows of the phone that are on this display as loans; true when there are, or could be, any. */
        private fun noteLoans(): Boolean {
            if (findLoans()) unresolved = false
            return borrowed.isNotEmpty() || unresolved
        }

        private inner class Started(val opened: Boolean, val problem: String? = null, val detail: String = "",
            /** Frames drawn before the launch, and whether the app was already in front here. */
            val framesBefore: Long = 0, val wasHere: Boolean = false)

        /** Starts [component] on this display and waits until its task is here. */
        private fun start(intent: Intent, component: android.content.ComponentName): Started {
            fun stopped() = operationProblem()?.let { Started(false, it) }
            val awakeNow = keepAwake(force = true)
            stopped()?.let { return it }
            if (!awakeNow) return Started(false, detail = "${backing.kind} display $displayId stays asleep")
            val name = component.packageName
            val framesBefore = frameSerial
            val phoneBefore = rawTasks(Display.DEFAULT_DISPLAY) ?: return Started(false, UNKNOWN_TASKS)
            val hereBefore = rawTasks(displayId) ?: return Started(false, UNKNOWN_TASKS)
            val inFront = hereBefore.any { it.packageName == name && (it.visible || it.focused) }
            val hereIds = hereBefore.mapTo(mutableSetOf()) { it.taskId }
            val phoneIds = phoneBefore.mapTo(mutableSetOf()) { it.taskId }
            phoneTasks += phoneIds
            val background = phoneBefore.filter { it.packageName == name && !it.visible && !it.focused }
            val waiting = background.firstOrNull { it.component == component } ?: background.firstOrNull()
            if (phoneBefore.any { it.packageName == name }) unresolved = true
            val mode = HiddenScreenPolicy.launch(name, hereBefore.map(taskView), phoneBefore.map(taskView), singleTask(component))
            val plain = plain(intent)
            var output = ""
            var confirmed = false
            // A picture from before the launch proves nothing about a link unless Android confirmed the start.
            fun opened(how: String) = Started(true, detail = how, framesBefore = framesBefore, wasHere = inFront && (plain || confirmed))
            fun failed(what: String) = Started(false, detail = "${backing.kind} display $displayId state " +
                "${displays.getDisplay(displayId)?.state} flags 0x${backing.flags.toString(16)} frames $frameSerial, $what, " +
                "interactive ${power.interactive(displayId)}, start: " + output.replace('\n', ' ').take(240).ifBlank { "no output" })
            fun added() = rawTasks(displayId).orEmpty().filter { it.taskId !in hereIds && it.activityType != ACTIVITY_TYPE_HOME }
            fun command(ownTask: Boolean): Boolean {
                if (operationProblem() != null) return false
                val request = Intent(intent)
                if (ownTask) request.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                val argv = HiddenScreenPolicy.startCommand(displayId, component.flattenToShortString(), request.flags,
                    request.action, request.categories.orEmpty(), if (plain) null else request.toUri(Intent.URI_INTENT_SCHEME))
                val shell = runCatching { kotlinx.coroutines.runBlocking { host.shell(*argv, timeoutMs = 6_000) } }
                output = shell.fold({ (it.output + "\n" + it.error).trim() }, { it.message.orEmpty() })
                return (!HiddenScreenPolicy.startFailed(shell.getOrNull()?.ok == true, output)).also { if (it) confirmed = true }
            }
            var direct = false
            fun startDirectly(): Boolean {
                if (direct || operationProblem() != null) return false
                direct = true
                val request = Intent(intent).apply { if (mode == HiddenScreenPolicy.Launch.OWN_TASK) addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK) }
                return runCatching {
                    context.startActivity(request, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
                }.onFailure { Log.w(TAG, "Direct start on display $displayId failed", it) }.isSuccess
            }
            fun stillWaiting() = waiting != null && rawTasks(Display.DEFAULT_DISPLAY).orEmpty()
                .any { it.taskId == waiting.taskId && !it.visible && !it.focused }
            /** Moves the app that waits on the phone here. */
            fun borrow() = waiting != null && operationProblem() == null && bring(waiting)

            if (mode == HiddenScreenPolicy.Launch.BORROW && stillWaiting()) {
                if (borrow()) {
                    if (plain || command(ownTask = false) || startDirectly()) return opened("moved from the phone")
                    stopped()?.let { return it }
                    return failed("the app was moved here but refused the link")
                }
                stopped()?.let { return it }
                // A second start could make Android move the phone's window itself.
                return Started(false, NOT_MOVED)
            }
            if (!command(ownTask = mode == HiddenScreenPolicy.Launch.OWN_TASK) && !startDirectly()) {
                stopped()?.let { return it }
                return failed("both ways to start it were refused")
            }
            // Some apps open a start page that hands over to the window waiting on the phone and closes itself.
            val mayHandOver = waiting != null && !inFront
            var shownSince = 0L
            var movedStray = false
            for (attempt in 0 until LAUNCH_CHECKS) {
                stopped()?.let { return it }
                val tasks = rawTasks(displayId).orEmpty().filter { it.packageName == name }
                val now = SystemClock.uptimeMillis()
                if (tasks.any { it.visible || it.focused }) {
                    if (shownSince == 0L) shownSince = now
                    if (!mayHandOver || now - shownSince >= HAND_OVER_MS) return opened("started")
                    SystemClock.sleep(100)
                    continue
                }
                shownSince = 0L
                val phone = rawTasks(Display.DEFAULT_DISPLAY).orEmpty()
                val stray = phone.firstOrNull { it.packageName == name && it.taskId !in phoneIds }
                val pulled = waiting != null && phone.any { it.taskId == waiting.taskId && (it.visible || it.focused) }
                when {
                    // It may be the user's own: it is moved as a loan and goes back, and is never closed.
                    stray != null && !movedStray -> { movedStray = true; bring(stray) }
                    stray != null && attempt == LAUNCH_CHECKS - 1 -> return Started(false, LANDED_ON_PHONE)
                    // The start page has already passed a link on to that window.
                    pulled -> return if (borrow()) opened("moved from the phone")
                        else Started(false, stopped()?.problem ?: LANDED_ON_PHONE).also { returnFocus() }
                }
                if (attempt == LAUNCH_CHECKS / 3) {
                    if (tasks.isEmpty() && stray == null && added().isEmpty()) startDirectly()
                    else tasks.firstOrNull()?.let { keepAwake(force = true); taskBridge.focus(it) }
                }
                SystemClock.sleep(100)
            }
            stopped()?.let { return it }
            val present = rawTasks(displayId).orEmpty().any { it.packageName == name }
            // Some systems never report tasks on such a display as visible: the picture decides.
            if (present && frameSerial > framesBefore) return opened("started")
            // An app may open through another package. On an occupied screen such a window can be somebody else's.
            if (!present && hereBefore.none { it.visible || it.focused } && added().any { it.visible || it.focused }) return opened("started")
            return failed("app window ${if (present) "present but not shown" else "missing"}")
        }

        /** Moves [task] from the phone to this display on loan ([borrowed]). */
        private fun bring(task: moe.n4tsu.dextop.plasma.TaskSnapshot): Boolean {
            borrowed += task.taskId
            if (!taskBridge.moveTaskToDisplay(task, displayId)) {
                borrowed -= task.taskId
                return false
            }
            repeat(20) {
                rawTasks(displayId)?.firstOrNull { it.taskId == task.taskId }?.let { moved ->
                    if (moved.windowingMode != TaskBridge.WINDOWING_MODE_FULLSCREEN)
                        taskBridge.setWindowingMode(moved, TaskBridge.WINDOWING_MODE_FULLSCREEN)
                    if (!moved.focused) taskBridge.focus(moved)
                    return true
                }
                SystemClock.sleep(100)
            }
            return false
        }

        /** What the display shows a few seconds after a launch. Only a frame drawn since the launch counts. */
        private fun picture(started: Started): Picture {
            var fresh = false
            repeat(DRAW_CHECKS) {
                val frame = backing.sink.frame(320)
                fresh = fresh || frame != null && (started.wasHere || backing.sink.readable > started.framesBefore)
                val shown = try { fresh && frame != null && !PreviewHealth.blank(frame) } finally { frame?.recycle() }
                // The picture counts only while an app is still here to draw it.
                if (shown && occupied()) return Picture.SHOWN
                if (operationProblem() != null) return Picture.NONE
                SystemClock.sleep(100)
            }
            return if (fresh && occupied()) Picture.BLACK else Picture.NONE
        }

        private fun occupied() = rawTasks(displayId)?.any { it.activityType != ACTIVITY_TYPE_HOME } != false

        /** Puts another kind of display in place of one that shows nothing; false when there is no other kind. */
        private fun replaceDisplay(tried: Set<HiddenScreenPolicy.Kind>): Boolean {
            if (operationProblem() != null) return false
            val next = runCatching { createDisplay(tried, like = backing.geometry) }
                .onFailure { Log.w(TAG, "No other kind of hidden display", it) }.getOrNull() ?: return false
            val old = synchronized(awakeLock) {
                letSleep()
                fingerDown = 0L
                backing.also { backing = next }
            }
            Log.w(TAG, "Hidden display ${old.geometry.displayId} (${old.kind}) shows nothing; using ${next.kind}")
            if (!release(old)) {
                retired += old
                opened.trySend(Unit)
            }
            return true
        }

        /** Moves borrowed apps back to the phone, behind what the user has in front. False while one is still here. */
        private fun returnBorrowed(): Boolean {
            if (!privileged()) return borrowed.isEmpty() && !unresolved || !valid()
            if (!noteLoans()) return true
            if (unresolved) return false
            val phone = rawTasks(Display.DEFAULT_DISPLAY) ?: return false
            val front = phone.firstOrNull { it.focused } ?: phone.firstOrNull { it.visible }
            val here = rawTasks(displayId) ?: return false
            for (task in here.filter { it.taskId in borrowed }) taskBridge.moveTaskToDisplay(task, Display.DEFAULT_DISPLAY)
            for (attempt in 0 until 10) {
                front?.let(taskBridge::focus)
                val left = rawTasks(displayId)?.mapTo(mutableSetOf()) { it.taskId } ?: return false
                borrowed.retainAll(left)
                if (borrowed.isEmpty()) return true
                SystemClock.sleep(100)
            }
            return false
        }

        private fun singleTask(component: android.content.ComponentName): Boolean = runCatching {
            context.packageManager.getActivityInfo(component, 0).launchMode in
                setOf(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, android.content.pm.ActivityInfo.LAUNCH_SINGLE_INSTANCE)
        }.getOrDefault(true)

        private fun failLaunch(message: String): Boolean { launchProblem = message; return false }

        override fun tasks(): List<DesktopTask>? = if (!open) null else rawTasks(displayId)?.map(taskView)

        override suspend fun showOnPhone(taskId: Int): Boolean = input {
            synchronized(taskLock) {
                if (phoneLocked()) return@synchronized false
                val task = rawTasks(displayId)?.firstOrNull {
                    it.taskId == taskId && (it.focused || it.visible) && DesktopTaskPolicy.closable(taskView(it), displayId, ownPackages)
                } ?: return@synchronized false
                if (!taskBridge.moveTaskToDisplay(task, Display.DEFAULT_DISPLAY)) return@synchronized false
                repeat(12) {
                    val moved = rawTasks(Display.DEFAULT_DISPLAY)?.firstOrNull { it.taskId == task.taskId }
                    if (moved != null) {
                        borrowed -= task.taskId
                        if (moved.windowingMode != TaskBridge.WINDOWING_MODE_FULLSCREEN)
                            taskBridge.setWindowingMode(moved, TaskBridge.WINDOWING_MODE_FULLSCREEN)
                        return@synchronized moved.focused || taskBridge.focus(moved)
                    }
                    SystemClock.sleep(100)
                }
                false
            }
        }

        private suspend fun removeWithTasks(): Boolean {
            if (!HiddenScreenPolicy.removeWithTasks(privileged(), ++failedCloses)) return false
            Log.w(TAG, "Removing hidden display $displayId together with its apps")
            if (!backing.handle.releaseDirectly()) return false
            repeat(10) { if (valid()) delay(100) }
            return !valid()
        }

        override suspend fun close() {
            // Work in progress sees this at its next check, so closing does not wait for a launch to time out.
            closing = true
            withContext(NonCancellable + Dispatchers.IO) {
                lane.run {
                    // The user's apps leave first; until then the display stays, and the watchdog tries again.
                    val returned = synchronized(taskLock) { runCatching { returnBorrowed() }.getOrDefault(false) }
                    if (!returned) {
                        Log.w(TAG, "Borrowed apps are still on display $displayId")
                        synchronized(awakeLock) { suspendDisplay() }
                        return@run
                    }
                    synchronized(awakeLock) { letSleep() }
                    val closed = !valid() || (privileged() && HiddenScreenPolicy.close(
                        tasks = { if (valid()) rawTasks(displayId)?.map { it.taskId } else emptyList() },
                        remove = { id -> if (valid()) rawTasks(displayId)?.firstOrNull { it.taskId == id }?.let(taskBridge::close) },
                        wait = { delay(100) },
                        release = { !valid() || backing.handle.release() },
                        closeSink = backing.sink::close,
                    )) || removeWithTasks()
                    if (closed) {
                        backing.sink.close()
                        active.remove(owner, this@Screen)
                    }
                }
            }
        }
    }

    private enum class Picture { SHOWN, BLACK, NONE }

    private companion object {
        const val TAG = "BackstageHiddenScreen"
        const val BLACK_NOTE = "Its picture is black: the app may be protected against screenshots. Read the screen listing."
        const val LAUNCH_CHECKS = 40
        const val HAND_OVER_MS = 1_500L
        const val DRAW_CHECKS = 30
        const val WAKE_SETTLE_MS = 600L
        const val ACTIVITY_TYPE_HOME = 2
        const val NOT_OPENED = "The app did not open on the per-app screen."
        const val UNKNOWN_TASKS = "Cannot verify which apps are open, so nothing was opened."
        const val NOT_MOVED = "This app allows one window only, and the one on the phone could not be moved here. Close it on the phone, then open it again."
        const val LANDED_ON_PHONE = "The app opened on the phone instead of the per-app screen."
        val forbiddenKeys = setOf(KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_NOTIFICATION, KeyEvent.KEYCODE_SEARCH)
        const val globalModifiers = KeyEvent.META_META_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_FUNCTION_ON

        fun keyEvent(down: Long, action: Int, key: Int, meta: Int) =
            KeyEvent(down, SystemClock.uptimeMillis(), action, key, 0, meta,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
    }
}

/**
 * Receives the display's frames. Only the newest image is held; it is copied into a bitmap when somebody looks, so an
 * unwatched screen costs no copies and the last frame of an animation is never missed.
 */
private class HiddenFrameSink(private val width: Int, private val height: Int, handler: Handler) {
    // One image held, two for acquireLatestImage to step through, one spare for the display to draw into.
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)
    val surface: Surface = reader.surface
    private var pending: Image? = null
    private var latest: Bitmap? = null
    private var closed = false
    private var packed: ByteBuffer? = null
    @Volatile var serial = 0L
        private set
    /** The [serial] of the newest frame that could be read. */
    @Volatile var readable = 0L
        private set

    init {
        reader.setOnImageAvailableListener({ drain() }, handler)
    }

    @Synchronized private fun drain() {
        if (closed) return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        pending?.close()
        pending = image
        serial++
    }

    private fun copyPending() {
        val image = pending ?: return
        pending = null
        image.use {
            val plane = it.planes.first()
            val rowBytes = width * 4
            if (plane.pixelStride != 4 || plane.rowStride < rowBytes) return
            val source = plane.buffer
            val start = source.position()
            if (start + (height - 1) * plane.rowStride + rowBytes > source.limit()) return
            val target = packed ?: ByteBuffer.allocateDirect(width * height * 4).also { buffer -> packed = buffer }
            target.clear()
            for (row in 0 until height) {
                val offset = start + row * plane.rowStride
                source.limit(offset + rowBytes)
                source.position(offset)
                target.put(source)
            }
            target.flip()
            val frame = latest ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap -> latest = bitmap }
            frame.copyPixelsFromBuffer(target)
            readable = serial
        }
    }

    @Synchronized fun frame(maxSide: Int): Bitmap? {
        if (closed) return null
        runCatching { copyPending() }.onFailure { Log.w("BackstageHiddenScreen", "Hidden frame unreadable", it) }
        val frame = latest ?: return null
        val side = maxOf(width, height)
        if (maxSide >= side) return frame.copy(Bitmap.Config.ARGB_8888, false)
        val scale = maxSide.toFloat() / side
        return Bitmap.createScaledBitmap(frame, (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1), true).let {
            if (it === frame) frame.copy(Bitmap.Config.ARGB_8888, false) else it
        }
    }

    @Synchronized fun close() {
        if (closed) return
        closed = true
        pending?.close()
        pending = null
        reader.close()
        latest?.recycle()
        latest = null
        packed = null
    }
}

/** Wakes one display's power group through the privileged power service. Never touches the phone's own screen. */
private class HiddenDisplayPower(private val host: DesktopHost) {
    private val int = Int::class.javaPrimitiveType!!
    private val long = Long::class.javaPrimitiveType!!
    private val type by lazy { Class.forName(INTERFACE) }

    /** Whether Android treats the display as in use, or null when this version cannot tell. */
    fun interactive(displayId: Int): Boolean? = runCatching {
        type.getMethod("isDisplayInteractive", int).invoke(host.systemService("power", INTERFACE), displayId) as? Boolean
    }.getOrNull()

    fun wake(displayId: Int): Boolean = call(displayId, "wake") { service ->
        type.getMethod("wakeUpWithDisplayId", long, int, String::class.java, String::class.java, int)
            .invoke(service, SystemClock.uptimeMillis(), WAKE_REASON_APPLICATION, "backstage:hidden", "com.android.shell", displayId)
    }

    /** Only for a display with a power group of its own. */
    fun sleep(displayId: Int): Boolean = call(displayId, "sleep") { service ->
        type.getMethod("goToSleepWithDisplayId", int, long, int, int).invoke(service, displayId, SystemClock.uptimeMillis(), 0, 0)
    }

    /** Restarts the display's own screen timeout. */
    fun stayAwake(displayId: Int): Boolean = call(displayId, "stay awake") { service ->
        type.getMethod("userActivity", int, long, int, int).invoke(service, displayId, SystemClock.uptimeMillis(), 0, 0)
    }

    private fun call(displayId: Int, what: String, block: (Any) -> Unit): Boolean = displayId > 0 && runCatching {
        block(checkNotNull(host.systemService("power", INTERFACE)) { "The power service is unavailable." })
    }.onFailure { Log.w("BackstageHiddenScreen", "Display $displayId: $what failed", it) }.isSuccess

    private companion object {
        const val INTERFACE = "android.os.IPowerManager"
        const val WAKE_REASON_APPLICATION = 2
    }
}

private class HiddenDisplayPlatform {
    private val manager = Class.forName(INTERFACE)
    private val callbackType = Class.forName("android.hardware.display.IVirtualDisplayCallback")
    private val config = Class.forName("android.hardware.display.VirtualDisplayConfig")
    private val builder = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
    private val create = manager.methods.single {
        it.name == "createVirtualDisplay" && config in it.parameterTypes && callbackType in it.parameterTypes
    }
    private val release = manager.getMethod("releaseVirtualDisplay", callbackType)

    /** [release] uses the privileged service, [releaseDirectly] this app's own connection: the callback's owner may end its display. */
    class Handle(val id: Int, val release: () -> Boolean, val releaseDirectly: () -> Boolean,
        /** Switches the display on or off; also through this app's own connection. */
        val show: (Boolean, Surface) -> Boolean)

    fun open(service: Any, name: String, surface: Surface, geometry: DesktopHost.Geometry, flags: Int): Handle {
        val int = Int::class.javaPrimitiveType!!
        val instance = builder.getConstructor(String::class.java, int, int, int)
            .newInstance(name, geometry.width, geometry.height, geometry.densityDpi)
        builder.getMethod("setFlags", int).invoke(instance, flags)
        builder.getMethod("setSurface", Surface::class.java).invoke(instance, surface)
        val descriptor = builder.getMethod("build").invoke(instance)
        val binder = Binder()
        val callback = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { proxy, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> name
                else -> null
            }
        }
        val arguments = create.parameterTypes.map {
            when (it) {
                config -> descriptor
                callbackType -> callback
                String::class.java -> "com.android.shell"
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                IBinder::class.java -> null
                else -> null
            }
        }.toTypedArray()
        val id = (create.invoke(service, *arguments) as Number).toInt()
        check(id > 0) { "Android refused the hidden display." }
        return Handle(id, { released(service, callback) }, { runCatching { ownService() }.getOrNull()?.let { released(it, callback) } == true },
            { on, surface -> runCatching { show(ownService(), callback, on, surface) }
                .onFailure { Log.w("BackstageHiddenScreen", "Hidden display ${if (on) "on" else "off"} failed", it) }.isSuccess })
    }

    /** Newer versions have no switch: there a display without a surface is off. */
    private fun show(service: Any, callback: Any, on: Boolean, surface: Surface) {
        val switch = runCatching { manager.getMethod("setVirtualDisplayState", callbackType, Boolean::class.javaPrimitiveType) }.getOrNull()
        if (switch != null) switch.invoke(service, callback, on)
        else manager.getMethod("setVirtualDisplaySurface", callbackType, Surface::class.java).invoke(service, callback, if (on) surface else null)
    }

    private fun released(service: Any, callback: Any): Boolean = runCatching { release.invoke(service, callback) }
        .onFailure { Log.w("BackstageHiddenScreen", "Hidden display release failed", it) }.isSuccess

    private fun ownService(): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "display")
        return checkNotNull(Class.forName("$INTERFACE\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder))
    }

    fun destroysContent(display: Display): Boolean = Display::class.java.getMethod("getRemoveMode").invoke(display) == 1

    fun hideIme(host: DesktopHost, displayId: Int): Boolean =
        runCatching {
            val wm = Class.forName("android.view.IWindowManager")
            val service = host.systemService("window", wm.name)
            wm.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(service, displayId, 2)
        }.isSuccess

    companion object { const val INTERFACE = "android.hardware.display.IDisplayManager" }
}
