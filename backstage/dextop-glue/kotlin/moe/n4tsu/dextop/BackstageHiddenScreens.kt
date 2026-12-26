package moe.n4tsu.dextop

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
import com.eggman.backstage.host.DesktopHost
import com.eggman.backstage.host.DesktopHostExtras
import com.eggman.backstage.host.DesktopInputMath
import com.eggman.backstage.host.DesktopTask
import com.eggman.backstage.host.DesktopTaskPolicy
import com.eggman.backstage.host.DesktopTyping
import com.eggman.backstage.host.HiddenInputLane
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.HiddenScreenHost
import com.eggman.backstage.host.HiddenScreenPolicy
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
    private val prefix = "${context.packageName}:Hidden:"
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
                active.values.map { screen ->
                    async {
                        if (!hasAccess || !screen.valid() || screen.closing || (screen.runsWhileLocked && !lockedAllowed))
                            screen.close()
                        else if (screen.runsWhileLocked) screen.keepAwake()
                    }
                }.awaitAll()
                when {
                    active.isNotEmpty() -> delay(1_000)
                    recover -> withTimeoutOrNull(if (hasAccess) 5_000L else 30_000L) { opened.receive() }
                    else -> opened.receive()
                }
            }
        }
    }

    private fun phoneLocked(): Boolean = keyguard.isKeyguardLocked ||
        displays.getDisplay(Display.DEFAULT_DISPLAY)?.state != Display.STATE_ON

    override fun hiddenScreenProblem(): String? = when {
        BuildConfig.DISTRIBUTION_CHANNEL == "play" -> "Hidden screens are unavailable in this build."
        Build.VERSION.SDK_INT < HiddenScreenPolicy.MIN_SDK -> "Hidden screens need Android 14 or later."
        !host.privilegedAvailable() -> "Connect privileged access to use a hidden screen."
        phoneLocked() && !runWhileLocked() -> "Unlock the phone to use a hidden screen."
        else -> null
    }

    override suspend fun openHiddenScreen(owner: String): HiddenScreen =
        // An open screen is handed out at once: work on it never waits for another display being created.
        active[owner]?.takeIf { it.operationProblem() == null } ?: createHiddenScreen(owner)

    @Suppress("DEPRECATION")
    private suspend fun createHiddenScreen(owner: String): HiddenScreen = withContext(Dispatchers.IO) {
        lifecycle.withLock {
            hiddenScreenProblem()?.let(::error)
            active[owner]?.let {
                it.operationProblem()?.let(::error)
                return@withLock it
            }
            check(active.size < HiddenScreenHost.MAX_SCREENS) { "All hidden screens are in use." }
            val metrics = DisplayMetrics()
            checkNotNull(displays.getDisplay(Display.DEFAULT_DISPLAY)) { "The phone display is unavailable." }.getRealMetrics(metrics)
            val geometry = HiddenScreenPolicy.geometry(-1, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            val name = prefix + UUID.randomUUID()
            val service = checkNotNull(host.systemService("display", HiddenDisplayPlatform.INTERFACE)) {
                "The privileged display service is unavailable."
            }
            val sink = HiddenFrameSink(geometry.width, geometry.height, frameHandler)
            try {
                for (flags in HiddenScreenPolicy.flags(Build.VERSION.SDK_INT, runWhileLocked())) {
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
                    val publishedDisplay = display
                    val actualFlags = display?.flags ?: 0
                    val effective = BackstageDisplayFlags.effective(flags, actualFlags)
                    val unlocked = BackstageDisplayFlags.runsWhileLocked(effective)
                    val supported = publishedDisplay != null && publishedDisplay.name == name &&
                        actualFlags and (BackstageDisplayFlags.DISPLAY_TRUSTED or Display.FLAG_PRIVATE) ==
                            BackstageDisplayFlags.DISPLAY_TRUSTED &&
                        effective == flags && runCatching { platform.destroysContent(publishedDisplay) }.getOrDefault(false) &&
                        (!phoneLocked() || unlocked)
                    if (!supported) {
                        check(handle.release()) { "The platform failed to release a refused hidden display." }
                        continue
                    }
                    if (!platform.hideIme(host, handle.id)) Log.w(TAG, "Hidden display ${handle.id}: the platform kept its keyboard policy")
                    return@withLock Screen(owner, name, geometry.copy(displayId = handle.id), unlocked, HiddenScreenPolicy.quiet(effective), handle, sink)
                        .also { screen ->
                            active[owner] = screen
                            opened.trySend(Unit)
                            if (unlocked) screen.keepAwake()
                        }
                }
                error(if (phoneLocked()) "This device could not keep a hidden screen running while locked."
                      else "The platform refused to create a trusted hidden screen that safely removes its apps.")
            } catch (failure: Exception) {
                sink.close()
                throw failure
            }
        }
    }

    override fun hiddenScreens(): List<HiddenScreen> = active.values.sortedBy { it.displayId }.filter { it.open }

    override suspend fun closeHiddenScreens() {
        val screens = lifecycle.withLock { active.values.toList() }
        coroutineScope { screens.map { async { it.close() } }.awaitAll() }
    }

    private fun rawTasks(displayId: Int) = runCatching { taskBridge.tasks(displayId) }
        .onFailure { Log.w(TAG, "Cannot list tasks on display $displayId", it) }.getOrNull()

    private fun clearOrphans(): Boolean {
        var cleared = true
        for (display in displays.displays.filter { it.displayId > 0 && it.name.startsWith(prefix) }) {
            if (active.values.any { it.displayId == display.displayId }) continue
            // The original owner callback is process-bound. Android releases its display on binder death.
            val tasks = rawTasks(display.displayId)
            if (tasks == null || tasks.isNotEmpty()) cleared = false
            tasks?.forEach { taskBridge.close(it) }
        }
        return cleared
    }

    private inner class Screen(
        override val owner: String,
        private val name: String,
        geometry: DesktopHost.Geometry,
        override val runsWhileLocked: Boolean,
        private val quiet: Boolean,
        private val handle: HiddenDisplayPlatform.Handle,
        private val sink: HiddenFrameSink,
    ) : HiddenScreen {
        override val displayId = geometry.displayId
        override val width = geometry.width
        override val height = geometry.height
        override val densityDpi = geometry.densityDpi
        private val lane = HiddenInputLane()
        private val taskLock = Any()
        private var awake: AutoCloseable? = null
        private var nextWake = 0L

        fun keepAwake() = synchronized(taskLock) {
            if (!open || !runsWhileLocked || !runWhileLocked()) return@synchronized
            val now = SystemClock.uptimeMillis()
            if (now < nextWake) return@synchronized
            val next = (host as? DesktopHostExtras)?.holdDesktopAwake(displayId, 90_000L)
            if (next != null) {
                awake?.close()
                awake = next
            }
            nextWake = now + if (next != null) 60_000 else 10_000
        }
        private var failedCloses = 0
        @Volatile var closing = false
            private set
        @Volatile override var launchProblem: String? = null
            private set

        fun valid() = displayId > 0 && displays.getDisplay(displayId)?.name == name
        override val open: Boolean get() = !closing && valid()

        override fun operationProblem(): String? = when {
            !open -> "The hidden screen is closed."
            !privileged() -> "Privileged access was lost."
            phoneLocked() && !(runsWhileLocked && runWhileLocked()) ->
                "Unlock the phone to work on this hidden screen."
            else -> null
        }

        override suspend fun captureFrame(): Bitmap? = captureFrame(Int.MAX_VALUE)

        override suspend fun captureFrame(maxSide: Int): Bitmap? {
            var frame: Bitmap? = null
            try {
                withContext(Dispatchers.IO) {
                    if (operationProblem() == null) frame = sink.frame(maxSide)
                }
                return frame
            } catch (e: CancellationException) {
                frame?.recycle()
                throw e
            }
        }

        private suspend fun input(block: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
            lane.run { operationProblem() == null && block() }
        }

        private fun send(event: InputEvent): Boolean = inject(event, displayId) {
            displayId > 0 && active[owner] === this && valid() && privileged() && host.geometry()?.displayId != displayId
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

        override fun launchRefusal(packageName: String): String? {
            operationProblem()?.let { return it }
            val desktop = host.geometry()?.displayId
            val ids = (listOfNotNull(Display.DEFAULT_DISPLAY, desktop) +
                active.values.filter { it.valid() }.map { it.displayId }).distinct().filter { it != displayId }
            return HiddenScreenPolicy.launchRefusal(packageName, displayId, desktop, ids.associateWith { id ->
                rawTasks(id)?.map(taskView)
            })
        }

        override fun launchPackage(packageName: String): Boolean {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return failLaunch("No launch activity is available for $packageName.")
            return launchIntent(intent)
        }

        override fun launchIntent(intent: Intent): Boolean = synchronized(taskLock) {
            launchProblem = null
            operationProblem()?.let { return failLaunch(it) }
            val safe = BackstageDesktopBridge.sanitizeLaunchIntent(intent, context.packageName)
                ?: return failLaunch("This app cannot be launched on a hidden screen.")
            val component = safe.component ?: safe.resolveActivity(context.packageManager)
                ?: return failLaunch("No app can open this on the hidden screen.")
            if (component.packageName in ownPackages || component.packageName == "android")
                return failLaunch("Choose a specific app to open on the hidden screen.")
            if (safe.hasCategory(Intent.CATEGORY_HOME) || safe.hasCategory(Intent.CATEGORY_SECONDARY_HOME))
                return failLaunch("The hidden screen has no launcher. Open the app directly.")
            if (!launches.add(component.packageName)) return failLaunch("This app is already being opened on another hidden screen.")
            try {
                launchRefusal(component.packageName)?.let { return failLaunch(it) }
                val phoneBefore = rawTasks(Display.DEFAULT_DISPLAY) ?: return failLaunch(UNKNOWN_TASKS)
                val here = rawTasks(displayId) ?: return failLaunch(UNKNOWN_TASKS)
                val agreed = takeovers.remove(component.packageName)
                val launch = HiddenScreenPolicy.launch(component.packageName, here.map(taskView), phoneBefore.map(taskView), singleTask(component))
                if (launch == HiddenScreenPolicy.Launch.TAKES_PHONE_TASK && !agreed)
                    return failLaunch(takeoverText(component.packageName) + " Ask with launch_app first.")
                val phoneIds = if (agreed) emptySet() else phoneBefore.mapTo(mutableSetOf()) { it.taskId }
                safe.component = component
                safe.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (launch == HiddenScreenPolicy.Launch.OWN_TASK) safe.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                val command = arrayOf("am", "start", "--display", displayId.toString(), "--windowingMode", "1",
                    "-n", component.flattenToShortString(), safe.toUri(Intent.URI_INTENT_SCHEME))
                val result = runCatching {
                    kotlinx.coroutines.runBlocking { host.shell(*command, timeoutMs = 4_000) }
                }.getOrNull()
                var movedBack = false
                for (attempt in 0 until LAUNCH_CHECKS) {
                    if (rawTasks(displayId)?.any { it.packageName == component.packageName && (it.visible || it.focused) } == true) {
                        if (!quiet) returnFocus()
                        return true
                    }
                    // Only a task this launch created may be moved or closed: the user can open the same app meanwhile.
                    val phone = rawTasks(Display.DEFAULT_DISPLAY)?.firstOrNull {
                        it.packageName == component.packageName && it.taskId !in phoneIds && (it.visible || it.focused)
                    }
                    if (phone != null && !movedBack) {
                        movedBack = true
                        if (!taskBridge.moveTaskToDisplay(phone, displayId)) return failOnPhone(phone, agreed)
                    } else if (phone != null && attempt == LAUNCH_CHECKS - 1) return failOnPhone(phone, agreed)
                    if ((phone == null && result?.ok != true) || operationProblem() != null) break
                    SystemClock.sleep(100)
                }
                failLaunch("Android did not confirm the app opened on the hidden screen.")
            } finally {
                launches.remove(component.packageName)
            }
        }

        /** Clears a stray window this launch left on the phone; a task the user already had is never closed. */
        private fun failOnPhone(task: moe.n4tsu.dextop.plasma.TaskSnapshot, usersTask: Boolean): Boolean {
            if (!usersTask) runCatching { taskBridge.close(task) }
            returnFocus()
            return failLaunch(LANDED_ON_PHONE)
        }

        private val takeovers = ConcurrentHashMap.newKeySet<String>()

        private fun singleTask(component: android.content.ComponentName): Boolean = runCatching {
            context.packageManager.getActivityInfo(component, 0).launchMode in
                setOf(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, android.content.pm.ActivityInfo.LAUNCH_SINGLE_INSTANCE)
        }.getOrDefault(true)

        private fun takeoverText(packageName: String): String {
            val name = runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)) } }.getOrDefault(packageName)
            return "$name is open in the background on your phone and allows one window only. Opening it on the hidden screen " +
                "takes it off the phone, and it closes with that screen: unsaved work in it would be lost."
        }

        override fun takeoverWarning(packageName: String): String? {
            val component = context.packageManager.getLaunchIntentForPackage(packageName)?.component ?: return null
            val launch = HiddenScreenPolicy.launch(packageName, rawTasks(displayId)?.map(taskView) ?: return null,
                rawTasks(Display.DEFAULT_DISPLAY)?.map(taskView) ?: return null, singleTask(component))
            return (takeoverText(packageName) + " Continue?").takeIf { launch == HiddenScreenPolicy.Launch.TAKES_PHONE_TASK }
        }

        override fun allowTakeover(packageName: String) { takeovers += packageName }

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
            if (!handle.releaseDirectly()) return false
            repeat(10) { if (valid()) delay(100) }
            return !valid()
        }

        override suspend fun close() {
            // Work in progress sees this at its next check, so closing does not wait for a launch to time out.
            closing = true
            withContext(NonCancellable + Dispatchers.IO) {
                lane.run {
                    synchronized(taskLock) {
                        awake?.close()
                        awake = null
                    }
                    val closed = !valid() || (privileged() && HiddenScreenPolicy.close(
                        tasks = { if (valid()) rawTasks(displayId)?.map { it.taskId } else emptyList() },
                        remove = { id -> if (valid()) rawTasks(displayId)?.firstOrNull { it.taskId == id }?.let(taskBridge::close) },
                        wait = { delay(100) },
                        release = { !valid() || handle.release() },
                        closeSink = sink::close,
                    )) || removeWithTasks()
                    if (closed) {
                        sink.close()
                        active.remove(owner, this@Screen)
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "BackstageHiddenScreen"
        const val LAUNCH_CHECKS = 40
        const val UNKNOWN_TASKS = "Cannot verify which apps are open, so nothing was opened."
        const val LANDED_ON_PHONE = "The app opened on the phone instead of the hidden screen."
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

    init {
        reader.setOnImageAvailableListener({ drain() }, handler)
    }

    @Synchronized private fun drain() {
        if (closed) return
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        pending?.close()
        pending = image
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
    class Handle(val id: Int, val release: () -> Boolean, val releaseDirectly: () -> Boolean)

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
        return Handle(id, { released(service, callback) }, { runCatching { ownService() }.getOrNull()?.let { released(it, callback) } == true })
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
