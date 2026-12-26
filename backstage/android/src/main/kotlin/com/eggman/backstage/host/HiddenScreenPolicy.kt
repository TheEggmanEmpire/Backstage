package com.eggman.backstage.host

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

object HiddenScreenPolicy {
    const val DESTROY_CONTENT = 1 shl 8
    /** Android 14: the first version where a display can have its own input focus. */
    const val MIN_SDK = 34
    /** With this flag, input here can never move the phone's focus. */
    fun quiet(flags: Int): Boolean = flags and QUIET != 0
    private const val PUBLIC = 1
    private const val OWN_CONTENT_ONLY = 1 shl 3
    private const val SUPPORTS_TOUCH = 1 shl 6
    private const val TRUSTED = 1 shl 10
    private const val FOCUS = LockedModeStatus.OWN_FOCUS
    private const val QUIET = LockedModeStatus.STEAL_TOP_FOCUS_DISABLED
    private const val UNLOCKED = LockedModeStatus.OWN_DISPLAY_GROUP or LockedModeStatus.ALWAYS_UNLOCKED

    fun flags(sdk: Int, allowLocked: Boolean): List<Int> = buildList {
        val base = PUBLIC or OWN_CONTENT_ONLY or TRUSTED or DESTROY_CONTENT
        // Without a focus of its own the display would take the phone's focus and close the keyboard the user types on.
        val focus = if (sdk >= MIN_SDK) listOf(FOCUS or QUIET, FOCUS) else emptyList()
        for (extra in if (allowLocked && sdk >= 33) listOf(UNLOCKED, 0) else listOf(0)) {
            for (bits in focus) {
                add(base or extra or bits or SUPPORTS_TOUCH)
                add(base or extra or bits)
            }
        }
    }

    const val IN_USE = "This app is open on a hidden screen, where an agent works in it. Opening it here would take it away: " +
        "wait until that work is done, or use another app."

    fun geometry(id: Int, width: Int, height: Int, dpi: Int): DesktopHost.Geometry {
        val short = minOf(width, height).coerceAtLeast(1)
        val scale = minOf(1.0, 1080.0 / short)
        return DesktopHost.Geometry(id, (short * scale).roundToInt(),
            (maxOf(width, height).coerceAtLeast(short) * scale).roundToInt(),
            (dpi * scale).roundToInt().coerceAtLeast(72))
    }

    fun launchRefusal(
        packageName: String, destination: Int, desktopId: Int?, screens: Map<Int, List<DesktopTask>?>,
    ): String? {
        for ((id, tasks) in screens) {
            if (id == destination) continue
            val where = when (id) {
                0 -> "the phone"
                desktopId -> "the desktop"
                else -> "another hidden screen"
            }
            if (tasks == null) return "Cannot verify which apps are open on $where."
            val task = tasks.firstOrNull { it.displayId == id && it.packageName == packageName && (id != 0 || it.visible || it.focused) }
            if (task != null) return "${task.name} is open on $where. Close it there before launching it on this hidden screen."
        }
        return null
    }

    enum class Launch { PLAIN, OWN_TASK, TAKES_PHONE_TASK }

    /**
     * How [packageName] can start [here]. An app that waits in the background on the phone gets a second task
     * ([Launch.OWN_TASK]), so the phone's stays as it is. An app that allows a [singleTask] only would be moved off the
     * phone and end with the hidden screen: [Launch.TAKES_PHONE_TASK] needs the user's yes.
     */
    fun launch(packageName: String, here: List<DesktopTask>, phone: List<DesktopTask>, singleTask: Boolean): Launch = when {
        here.any { it.packageName == packageName } || phone.none { it.packageName == packageName } -> Launch.PLAIN
        singleTask -> Launch.TAKES_PHONE_TASK
        else -> Launch.OWN_TASK
    }

    /**
     * Whether a display may be removed although its tasks could not be ended one by one: nothing can list or end them
     * without privileged access, and a task that ignores [FORCE_AFTER] rounds will not end either. Only displays that
     * destroy their content on removal are ever used, so their apps end with them.
     */
    fun removeWithTasks(privileged: Boolean, failedCloses: Int): Boolean = !privileged || failedCloses >= FORCE_AFTER

    const val FORCE_AFTER = 3

    /** Preserve the sink if release fails. A display may outlive its privileged connection. */
    suspend fun close(
        tasks: () -> List<Int>?, remove: (Int) -> Unit, wait: suspend () -> Unit,
        release: () -> Boolean, closeSink: () -> Unit,
    ): Boolean {
        repeat(16) {
            val remaining = tasks()
            if (remaining?.isEmpty() == true) {
                if (!release()) return false
                closeSink()
                return true
            }
            remaining?.forEach(remove)
            wait()
        }
        return false
    }
}

/** Cancellation releases this display's lane without affecting any other display. */
class HiddenInputLane {
    private val mutex = Mutex()
    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }
}
