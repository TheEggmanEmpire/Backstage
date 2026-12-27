package com.eggman.backstage.host

import android.content.Intent
import android.graphics.Bitmap

/**
 * Phone-sized displays apps run on without covering the phone: no launcher, no taskbar. Each belongs to one agent or
 * was opened by the user ([HiddenScreen.owner]), so several can be used at the same time. The Dextop glue
 * implements it on the object registered as [DesktopHosts.current]; the library checks
 * `DesktopHosts.current as? HiddenScreenHost` and works without it.
 */
interface HiddenScreenHost {
    /** Why no per-app screen can be opened right now (no privileged access, unsupported Android), or null when one can. */
    fun hiddenScreenProblem(): String?

    /**
     * The per-app screen of [owner], created when it has none. Throws [IllegalStateException] with a readable reason
     * when the platform refuses the display or [MAX_SCREENS] are open.
     */
    suspend fun openHiddenScreen(owner: String): HiddenScreen

    /** One more screen for the user, under a name no other screen has. */
    suspend fun openUserScreen(): HiddenScreen = openHiddenScreen(nextUserOwner(hiddenScreens().map { it.owner }))

    /** Every open per-app screen, oldest first. */
    fun hiddenScreens(): List<HiddenScreen>

    /** Closes the agents' per-app screens (Stop). Those the user opened stay. */
    suspend fun closeHiddenScreens()

    companion object {
        /** The main agent's screen plus one for each subagent that can run at once. */
        const val MAX_SCREENS = 5
        /** [HiddenScreen.owner] of the main agent's screen. */
        const val MAIN_OWNER = "main"
        private const val USER_PREFIX = "user-"
        /** Whether the user opened this screen; only the user closes it. */
        fun isUsers(owner: String): Boolean = owner.startsWith(USER_PREFIX)
        /** An unused [HiddenScreen.owner] for one more screen of the user. */
        fun nextUserOwner(taken: Collection<String>): String =
            generateSequence(1) { it + 1 }.map { USER_PREFIX + it }.first { it !in taken }
    }
}

/** The per-app screen where [packageName] is open; launching it elsewhere would pull it away from the agent working there. */
fun DesktopHosts.hiddenScreenWith(packageName: String): HiddenScreen? =
    hidden()?.hiddenScreens()?.firstOrNull { screen -> screen.tasks()?.any { it.packageName == packageName } == true }

/** One hidden display. Coordinates are its own display pixels. Input on one screen never waits for another screen. */
interface HiddenScreen {
    val owner: String
    val displayId: Int
    val width: Int
    val height: Int
    val densityDpi: Int
    /** False once the display was closed or lost. */
    val open: Boolean
    val runsWhileLocked: Boolean get() = false
    val launchProblem: String? get() = null
    /** What to know about the last launch that worked, or null. */
    val launchNote: String? get() = null
    /** Whether the display is gone and its place is free; [open] is already false while it is closing. */
    val removed: Boolean get() = !open
    fun operationProblem(): String? = if (open) null else "The per-app screen is closed."

    /** Latest frame, or null when the display has drawn none. The caller owns the bitmap. */
    suspend fun captureFrame(): Bitmap?
    suspend fun captureFrame(maxSide: Int): Bitmap? = captureFrame()
    /** Grows with every frame the display draws: an unchanged value means an unchanged picture. */
    val frameSerial: Long get() = 0

    /** One step of the user's finger on the live picture of display [displayId] ([PlayerFit] actions), in its pixels. */
    suspend fun userTouch(displayId: Int, action: Int, x: Float, y: Float): Boolean = false

    suspend fun tap(x: Float, y: Float): Boolean
    suspend fun longPress(x: Float, y: Float, durationMs: Long = 650): Boolean
    suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean
    /** A key event on this display. Keys that act on the whole phone ([com.eggman.backstage.exec.DesktopKeyPolicy]) are refused. */
    suspend fun key(keyCode: Int, metaState: Int = 0): Boolean
    /** Text as key events; false for text the key map cannot produce. Never uses the clipboard. */
    suspend fun typeText(text: String): Boolean

    /**
     * Why [packageName] may not be opened here, or null: it is in use on the phone, on the desktop or on another
     * per-app screen, and opening it here would take it away from there.
     */
    fun launchRefusal(packageName: String): String?
    fun launchPackage(packageName: String): Boolean
    fun launchIntent(intent: Intent): Boolean

    /** App tasks on this display only, top-most first; null when they cannot be listed. */
    fun tasks(): List<DesktopTask>?

    /** Moves the top app to the phone's own screen, for a step only the user can do. */
    suspend fun showOnPhone(taskId: Int): Boolean

    /** Ends this display's tasks, then removes the display: its apps never move to the phone's screen. */
    suspend fun close()
}

fun DesktopHosts.hidden(): HiddenScreenHost? = current as? HiddenScreenHost
