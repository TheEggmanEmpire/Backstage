package com.eggman.backstage.host

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import kotlin.math.abs

/** One built-in screen of the phone in its upright position. */
data class DeviceScreen(val width: Int, val height: Int, val densityDpi: Int) {
    /** In square dp, so a sharper panel does not count as a larger one. */
    internal val area get() = width.toDouble() * height / densityDpi / densityDpi
    /** The same screen at another resolution or display size. */
    internal fun sameAs(other: DeviceScreen): Boolean {
        val mine = width.toFloat() / height
        return abs(mine - other.width.toFloat() / other.height) < mine * 0.02f
    }
    override fun toString() = "${width}x$height@$densityDpi"
}

/**
 * The phone's built-in screens; a foldable has more than one. Android lists the ones that are switched off as well. Where
 * a device does not, each screen is known from the first time Backstage ran on it.
 */
object DeviceScreens {
    private const val PREFS = "device_screens"
    private const val KEY = "known"
    /** DisplayManager.DISPLAY_CATEGORY_ALL_INCLUDING_DISABLED */
    private const val ALL_DISPLAYS = "android.hardware.display.category.ALL_INCLUDING_DISABLED"
    /** Display.TYPE_INTERNAL */
    private const val INTERNAL = 1

    /** The screens by the choice that stands for them, or nothing on a phone with a single one. */
    fun choices(context: Context): Map<AppScreenSize, DeviceScreen> = named(refresh(context))

    /** Notes the screens there are at this moment and returns all known ones. */
    @Synchronized
    fun refresh(context: Context): List<DeviceScreen> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val known = decode(prefs.getString(KEY, null))
        val all = merge(known, detect(context))
        if (all != known) prefs.edit().putString(KEY, all.joinToString(",")).apply()
        return all
    }

    private fun detect(context: Context): List<DeviceScreen> {
        val displays = context.getSystemService(DisplayManager::class.java) ?: return emptyList()
        val current = displays.getDisplay(Display.DEFAULT_DISPLAY)
        val others = runCatching { displays.getDisplays(ALL_DISPLAYS).toList() }.getOrDefault(emptyList())
            .filter { it.displayId != Display.DEFAULT_DISPLAY && isInternal(it) }
        // The screen in use comes last: its values are the ones the user sees.
        return (others + listOfNotNull(current)).mapNotNull { runCatching { measure(it) }.getOrNull() }
    }

    private fun isInternal(display: Display): Boolean =
        runCatching { Display::class.java.getMethod("getType").invoke(display) == INTERNAL }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun measure(display: Display): DeviceScreen? {
        val metrics = DisplayMetrics().also(display::getRealMetrics)
        val turned = display.rotation == Surface.ROTATION_90 || display.rotation == Surface.ROTATION_270
        val screen = if (turned) DeviceScreen(metrics.heightPixels, metrics.widthPixels, metrics.densityDpi)
            else DeviceScreen(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        return screen.takeIf { it.width > 0 && it.height > 0 && it.densityDpi > 0 }
    }

    internal fun merge(known: List<DeviceScreen>, seen: List<DeviceScreen>): List<DeviceScreen> =
        seen.fold(known) { all, screen -> if (screen in all) all else all.filterNot(screen::sameAs) + screen }

    internal fun named(screens: List<DeviceScreen>): Map<AppScreenSize, DeviceScreen> {
        val bySize = screens.sortedByDescending { it.area }
        if (bySize.size < 2) return emptyMap()
        return buildMap {
            put(AppScreenSize.INNER_SCREEN, bySize.first())
            if (bySize.size > 2) put(AppScreenSize.MIDDLE_SCREEN, bySize[1])
            put(AppScreenSize.OUTER_SCREEN, bySize.last())
        }
    }

    internal fun decode(text: String?): List<DeviceScreen> = text.orEmpty().split(',').mapNotNull { entry ->
        val (width, height, dpi) = Regex("(\\d{1,5})x(\\d{1,5})@(\\d{1,4})").matchEntire(entry)?.destructured ?: return@mapNotNull null
        DeviceScreen(width.toInt(), height.toInt(), dpi.toInt()).takeIf { it.width > 0 && it.height > 0 && it.densityDpi > 0 }
    }
}
