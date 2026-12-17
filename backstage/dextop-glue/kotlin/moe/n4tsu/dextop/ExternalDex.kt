package moe.n4tsu.dextop

import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.util.DisplayMetrics
import android.view.Display
import com.eggman.backstage.host.DesktopDisplayPolicy
import com.eggman.backstage.host.DesktopHost
import java.util.concurrent.Executor

/** Observe a Samsung desktop without creating a display, changing DeX settings or taking ownership.
 * Only topology changes and activity launches probe tasks. Input reads the cached display identity. */
internal class ExternalDex(
    private val context: Context,
    private val main: Handler,
    private val io: Executor,
    private val hasDesktopTask: (Int) -> Boolean,
    private val changed: () -> Unit,
) : DisplayManager.DisplayListener {
    private val manager = context.getSystemService(DisplayManager::class.java)
    private val samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
    private var generation = 0L
    private var launchedOn: Int? = null
    @Volatile var checking = false
        private set
    @Volatile private var selected: Display? = null
    @Volatile private var current: DesktopHost.Geometry? = null

    fun install() {
        if (!samsung) return
        manager.registerDisplayListener(this, main)
        scan()
    }

    fun geometry(): DesktopHost.Geometry? {
        val d = selected ?: return null
        return current?.takeIf { it.displayId == d.displayId && d.isValid && d.state == Display.STATE_ON }
    }

    override fun onDisplayAdded(displayId: Int) = scan()
    override fun onDisplayChanged(displayId: Int) = scan()
    override fun onDisplayRemoved(displayId: Int) {
        if (launchedOn == displayId) launchedOn = null
        if (selected?.displayId == displayId) publish(null)
        scan()
    }

    @Suppress("DEPRECATION")
    private fun publish(display: Display?) {
        val next = display?.let { d ->
            val metrics = DisplayMetrics().also { d.getRealMetrics(it) }
            DesktopDisplayPolicy.geometry(d.displayId, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        }
        selected = display
        if (next == current) return
        current = next
        changed()
    }

    private fun desktopMode(d: Display): Boolean = runCatching {
        val config = context.createDisplayContext(d).resources.configuration
        (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK ||
            listOf("semDesktopModeEnabled", "dexMode").any { field ->
                runCatching { config.javaClass.getField(field).getInt(config) > 0 }.getOrDefault(false)
            }
    }.getOrDefault(false)

    fun scan(activityDisplay: Int? = null) {
        if (!samsung) return
        val token = ++generation
        val ids = runCatching { ExternalDisplayDetector(context).snapshot().displayIds.toMutableSet() }
            .getOrDefault(mutableSetOf())
        // On builds that restrict both getType and getAddress, Android still describes the
        // display type in DisplayInfo. Never infer physical hardware from a name or size.
        manager.displays.filter { d ->
            val info = d.toString()
            info.contains("type EXTERNAL,") || info.contains("type WIFI,") || info.contains("type HDMI,")
        }.mapTo(ids) { it.displayId }
        val candidates = ids.mapNotNull { manager.getDisplay(it) }.filter {
            it.displayId > 0 && it.isValid && it.state == Display.STATE_ON &&
                it.flags and Display.FLAG_PRIVATE == 0
        }
        if (candidates.any { it.displayId == activityDisplay }) launchedOn = activityDisplay
        fun eligible(d: Display, task: Boolean) = DesktopDisplayPolicy.externalDex(
            samsung, d.displayId, d.displayId in ids, d.isValid && d.state == Display.STATE_ON &&
                d.flags and Display.FLAG_PRIVATE == 0, desktopMode(d), d.displayId == launchedOn, task,
        )
        val known = candidates.firstOrNull { it.displayId == launchedOn && eligible(it, false) }
            ?: candidates.singleOrNull { eligible(it, false) }
        checking = known == null && candidates.isNotEmpty()
        if (!checking) {
            publish(known)
            return
        }
        if (candidates.none { it.displayId == selected?.displayId }) publish(null)
        io.execute {
            val found = candidates.singleOrNull { d -> runCatching { hasDesktopTask(d.displayId) }.getOrDefault(false) }
            main.post {
                if (generation == token) {
                    publish(found?.takeIf { eligible(it, true) })
                    checking = false
                }
            }
        }
    }
}
