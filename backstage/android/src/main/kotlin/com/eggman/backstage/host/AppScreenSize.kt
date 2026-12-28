package com.eggman.backstage.host

import kotlin.math.abs
import kotlin.math.roundToInt

/** The size of the screen a per-app screen gives its app; [widthDp] is 0 for sizes that depend on the device or the user. */
enum class AppScreenSize(val label: String, val widthDp: Int = 0, val heightDp: Int = 0) {
    PHONE("Like this phone"),
    /** A foldable's own screens, whichever one is in use ([DeviceScreens]). */
    INNER_SCREEN("Inner screen"),
    MIDDLE_SCREEN("Half-open screen"),
    OUTER_SCREEN("Outer screen"),
    SMALL_PHONE("Small phone", 360, 640),
    LARGE_PHONE("Large phone", 480, 960),
    TABLET("Tablet", 800, 1280),
    TABLET_LANDSCAPE("Tablet, landscape", 1280, 800),
    CUSTOM("Custom");

    companion object {
        /** Smaller screens break most apps; larger ones only cost memory. */
        val CUSTOM_RANGE = 240..1920
        fun parse(name: String?): AppScreenSize = entries.firstOrNull { it.name == name } ?: PHONE
    }
}

/** How wide a popped-out per-app screen opens, as a share of the phone's short side; null: the size the user gave the last one. */
enum class AppPopupSize(val label: String, val fraction: Float?) {
    LAST("Last used", null),
    SMALL("Small", 0.4f),
    MEDIUM("Medium", 0.6f),
    LARGE("Large", 0.85f);

    companion object {
        fun parse(name: String?): AppPopupSize = entries.firstOrNull { it.name == name } ?: LAST
    }
}

object AppPopupResize {
    /**
     * New width of a [width] x [height] picture whose corner is dragged outwards by [dx] and [dy] (negative: inwards).
     * The direction that changes the window more decides, so a tall window follows an upward drag as well; opposite
     * directions cancel each other out.
     */
    fun width(width: Int, height: Int, dx: Float, dy: Float): Int {
        val fromHeight = if (height > 0) dy * width / height else 0f
        val change = when {
            dx * fromHeight < 0 -> dx + fromHeight
            abs(dx) >= abs(fromHeight) -> dx
            else -> fromHeight
        }
        return (width + change).roundToInt()
    }
}
