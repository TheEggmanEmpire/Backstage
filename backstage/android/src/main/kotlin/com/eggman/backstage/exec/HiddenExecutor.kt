package com.eggman.backstage.exec

import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import com.eggman.backstage.cursor.CursorEvent
import com.eggman.backstage.host.HiddenLaunch
import com.eggman.backstage.host.HiddenScreen

/** Accessibility and input for one owner's display. */
class HiddenExecutor(val hiddenScreen: HiddenScreen, ownPackages: Set<String>) : SecondaryDisplayExecutor(ownPackages) {
    override val kind = TargetKind.HIDDEN
    override val displayId get() = hiddenScreen.displayId
    override val width get() = hiddenScreen.width
    override val height get() = hiddenScreen.height
    override val description get() = "the per-app screen (display $displayId, ${width}x$height)"

    override fun preferNodeClick() = true
    override fun screenshotAllowed() = hiddenScreen.operationProblem() == null
    override suspend fun captureOwnFrame() = hiddenScreen.captureFrame()
    override suspend fun typeOnDisplay(text: String) = hiddenScreen.typeText(text)
    override fun launchUriIntent(intent: Intent) = hiddenScreen.launchIntent(intent)
    override fun launchUriProblem() = hiddenScreen.launchProblem

    override suspend fun screen(): ScreenState {
        hiddenScreen.operationProblem()?.let(::error)
        return super.screen()
    }

    override suspend fun observe(): Pair<ScreenState, ScreenCapture?> {
        hiddenScreen.operationProblem()?.let(::error)
        return super.observe()
    }

    override suspend fun clickElement(element: UiElement, long: Boolean): ActionResult =
        elementProblem(element)?.let(ActionResult::fail) ?: super.clickElement(element, long)

    override suspend fun scrollElement(element: UiElement?, direction: String): ActionResult =
        elementProblem(element)?.let(ActionResult::fail) ?: super.scrollElement(element, direction)

    override fun elementGone(element: UiElement): String? = elementProblem(element)

    /**
     * A node keeps working after its app moved to another display, where an action through it would touch the user's
     * screen. Only elements whose window is still on this display are used.
     */
    private fun elementProblem(element: UiElement?): String? {
        hiddenScreen.operationProblem()?.let { return it }
        val node = element?.handle as? AccessibilityNodeInfo ?: return null
        val windows = a11y()?.windowsOn(displayId) ?: return null
        return ELEMENT_GONE.takeIf { windows.none { it.id == node.windowId } }
    }

    override suspend fun tap(x: Float, y: Float) = perform("Tap", CursorEvent.Tap(displayId, x, y)) { hiddenScreen.tap(x, y) }
    override suspend fun longPress(x: Float, y: Float, durationMs: Long) =
        perform("Long press", CursorEvent.LongPress(displayId, x, y, durationMs)) { hiddenScreen.longPress(x, y, durationMs) }
    override suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) =
        perform("Swipe", CursorEvent.Swipe(displayId, x1, y1, x2, y2, durationMs)) { hiddenScreen.swipe(x1, y1, x2, y2, durationMs) }

    private suspend fun perform(label: String, cursorEvent: CursorEvent?, block: suspend () -> Boolean): ActionResult {
        hiddenScreen.operationProblem()?.let { return ActionResult.fail(it) }
        cursorEvent?.let { cursor(it) }
        return if (block()) ActionResult.ok(label) else ActionResult.fail("$label was rejected on the per-app screen.")
    }

    override suspend fun setText(element: UiElement?, text: String) =
        elementProblem(element)?.let(ActionResult::fail) ?: enterText(element, text)

    override suspend fun key(name: String): ActionResult {
        val normalized = KeyNames.normalize(name)
        if (normalized in setOf("home", "recents", "notifications", "notification"))
            return ActionResult.fail("The per-app screen has no $normalized view. Use launch_app to open an app.")
        val chord = KeyNames.chord(name) ?: return ActionResult.fail("Unknown key '$name'")
        return keyChord(chord.first, chord.second, name)
    }

    override suspend fun keyChord(keyCode: Int, metaState: Int, label: String): ActionResult {
        if (keyCode in setOf(3, 83, 187) || DesktopShortcuts.match(DesktopShortcuts.Chord(keyCode, metaState))?.route
            in setOf(ShortcutRoute.DESKTOP_HOME, ShortcutRoute.REFUSED, ShortcutRoute.CLOSE_WINDOW))
            return ActionResult.fail("This key is unavailable on the per-app screen. Use the app's own controls or launch_app.")
        return perform("Pressed $label", null) {
            (keyCode == 66 && metaState == 0 && a11y()?.imeEnter(displayId) == true) || hiddenScreen.key(keyCode, metaState)
        }
    }

    override suspend fun launchApp(packageName: String, slot: String?, bounds: Box?, window: LaunchWindow, position: PopupPosition) =
        opening {
            if (slot != null || bounds != null || window == LaunchWindow.POPUP) {
                return@opening ActionResult.fail("Apps on a per-app screen open fullscreen without slots or custom bounds.")
            }
            if (hiddenScreen.launchPackage(packageName)) ActionResult.ok("Opened $packageName on the per-app screen (display $displayId)." + hiddenScreen.launchNote?.let { " $it" }.orEmpty())
            else ActionResult.fail(hiddenScreen.launchProblem ?: "Could not open $packageName on the per-app screen.")
        }

    override suspend fun openUri(uri: String) =
        hiddenScreen.operationProblem()?.let(ActionResult::fail) ?: opening { openDisplayUri(uri, "the per-app screen") }

    /** A launch can move the screen to another display with another size. */
    private suspend fun opening(launch: suspend () -> ActionResult): ActionResult {
        val display = displayId
        return try { HiddenLaunch.run(launch) } finally { if (displayId != display) forgetScreenshot() }
    }

    suspend fun showOnPhone(taskId: Int): ActionResult = perform("Opened the app on the phone for the user", null) { hiddenScreen.showOnPhone(taskId) }

    private companion object {
        const val ELEMENT_GONE = "That element is no longer on the per-app screen. Look at the screen again (get_screen), then act."
    }
}
