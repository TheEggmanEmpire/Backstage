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
    private const val PRESENTATION = 1 shl 1
    private const val OWN_CONTENT_ONLY = 1 shl 3
    private const val SUPPORTS_TOUCH = 1 shl 6
    private const val SYSTEM_DECORATIONS = 1 shl 9
    private const val TRUSTED = 1 shl 10
    private const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
    private const val DEVICE_DISPLAY_GROUP = 1 shl 15
    private const val FOCUS = LockedModeStatus.OWN_FOCUS
    private const val QUIET = LockedModeStatus.STEAL_TOP_FOCUS_DISABLED
    private const val OWN_GROUP = LockedModeStatus.OWN_DISPLAY_GROUP
    private const val BASE = PUBLIC or OWN_CONTENT_ONLY or TRUSTED or DESTROY_CONTENT

    /**
     * Ways to build the display. Vendors differ in which one lets apps draw, so a launch that shows nothing moves on to
     * the next kind, and the kind that worked is tried first from then on.
     */
    enum class Kind(internal val flags: Int) {
        /** A power group of its own: independent of the phone's screen, but it must be woken and kept awake. */
        OWN_POWER(OWN_GROUP or TOUCH_FEEDBACK_DISABLED),
        /** Shares the phone's power state, like the desktop. */
        SHARED_POWER(0),
        /** [SHARED_POWER] with system decorations, for systems that only start apps on such a screen. */
        DECORATED(SYSTEM_DECORATIONS),
    }

    data class Rung(val kind: Kind, val flags: Int)

    fun ownPower(flags: Int): Boolean = flags and OWN_GROUP != 0

    /** The displays to ask Android for, best first. [preferred] is the kind that is known to work on this phone. */
    fun rungs(sdk: Int, allowLocked: Boolean, preferred: Kind? = null, except: Set<Kind> = emptySet()): List<Rung> = buildList {
        // Without a focus of its own the display would take the phone's focus and close the keyboard the user types on.
        if (sdk < MIN_SDK) return@buildList
        for (kind in Kind.entries.sortedBy { it != preferred }) {
            if (kind in except) continue
            // Only the user's opt-in lets apps run on while the phone is locked.
            val locks = if (allowLocked && kind == Kind.OWN_POWER) listOf(LockedModeStatus.ALWAYS_UNLOCKED, 0) else listOf(0)
            val group = if (kind == Kind.OWN_POWER) DEVICE_DISPLAY_GROUP else 0
            for (lock in locks) for (focus in listOf(FOCUS or QUIET, FOCUS))
                for (extra in listOf(SUPPORTS_TOUCH or PRESENTATION or group, SUPPORTS_TOUCH, 0))
                    add(Rung(kind, BASE or kind.flags or lock or focus or extra))
        }
    }

    const val IN_USE = "This app is open on a per-app screen. Opening it here would take it away from there. " +
        "Work in it on that screen (launch_app with screen hidden) if this task may, otherwise ask the user to close it there."

    /** A screen of [widthDp] x [heightDp] at the phone's density, scaled down like the phone-sized one. */
    fun geometryOf(id: Int, widthDp: Int, heightDp: Int, dpi: Int): DesktopHost.Geometry =
        scaled(id, widthDp.coerceAtLeast(1) * dpi / 160.0, heightDp.coerceAtLeast(1) * dpi / 160.0, dpi)

    /** A screen that lays apps out like [screen] of a foldable. */
    fun geometryOf(id: Int, screen: DeviceScreen): DesktopHost.Geometry =
        scaled(id, screen.width.toDouble(), screen.height.toDouble(), screen.densityDpi)

    private fun scaled(id: Int, width: Double, height: Double, dpi: Int): DesktopHost.Geometry {
        val scale = minOf(1.0, 1080.0 / minOf(width, height), 2560.0 / maxOf(width, height))
        return DesktopHost.Geometry(id, (width * scale).roundToInt(), (height * scale).roundToInt(),
            (dpi * scale).roundToInt().coerceAtLeast(72))
    }

    fun geometry(id: Int, width: Int, height: Int, dpi: Int): DesktopHost.Geometry {
        val short = minOf(width, height).coerceAtLeast(1)
        val scale = minOf(1.0, 1080.0 / short)
        return DesktopHost.Geometry(id, (short * scale).roundToInt(),
            (maxOf(width, height).coerceAtLeast(short) * scale).roundToInt(),
            (dpi * scale).roundToInt().coerceAtLeast(72))
    }

    /**
     * Why [packageName] cannot open on [destination], or null. An app in front on the phone opens in a second window,
     * unless it allows a [singleTask] only.
     */
    fun launchRefusal(
        packageName: String, destination: Int, desktopId: Int?, screens: Map<Int, List<DesktopTask>?>, singleTask: Boolean = true,
    ): String? {
        for ((id, tasks) in screens) {
            if (id == destination) continue
            val where = when (id) {
                0 -> "the phone"
                desktopId -> "the desktop"
                else -> "another per-app screen"
            }
            if (tasks == null) return "Cannot verify which apps are open on $where."
            if (id == 0 && !singleTask) continue
            val task = tasks.firstOrNull { it.displayId == id && it.packageName == packageName && (id != 0 || it.visible || it.focused) }
            if (task != null) return "${task.name} is open on $where. Close it there before launching it on this per-app screen."
        }
        return null
    }

    enum class Launch { PLAIN, OWN_TASK, BORROW }

    /**
     * How [packageName] can start [here]. An app that waits in the background on the phone gets a second task
     * ([Launch.OWN_TASK]), so the phone's stays as it is. An app that allows a [singleTask] only is moved here and goes
     * back to the phone when the per-app screen closes ([Launch.BORROW]).
     */
    fun launch(packageName: String, here: List<DesktopTask>, phone: List<DesktopTask>, singleTask: Boolean): Launch = when {
        here.any { it.packageName == packageName } || phone.none { it.packageName == packageName } -> Launch.PLAIN
        singleTask -> Launch.BORROW
        else -> Launch.OWN_TASK
    }

    /** `am start` for one display. [uri] carries data and extras; a plain app start needs none. */
    fun startCommand(displayId: Int, component: String, flags: Int, action: String?, categories: Set<String>, uri: String?): Array<String> =
        buildList {
            addAll(listOf("am", "start", "--display", displayId.toString(), "--windowingMode", "1"))
            if (uri == null) {
                action?.let { addAll(listOf("-a", it)) }
                categories.sorted().forEach { addAll(listOf("-c", it)) }
                addAll(listOf("-f", "0x" + flags.toString(16)))
            }
            addAll(listOf("-n", component))
            uri?.let(::add)
        }.toTypedArray()

    /** `am start` exits with 0 for some failures and only prints them. */
    fun startFailed(ok: Boolean, output: String): Boolean = !ok || Regex("(?m)^(Error|Exception|Status: error)").containsMatchIn(output)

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
