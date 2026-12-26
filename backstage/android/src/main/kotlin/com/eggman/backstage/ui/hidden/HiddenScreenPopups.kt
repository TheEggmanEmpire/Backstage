package com.eggman.backstage.ui.hidden

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.hidden
import com.eggman.backstage.overlay.Overlay
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a popped-out hidden screen sits. Pure. */
internal data class PopupBox(val x: Int, val y: Int, val width: Int, val height: Int) {
    /** Keeps the window on the screen and its bar reachable. */
    fun within(areaWidth: Int, areaHeight: Int, minWidth: Int, bar: Int): PopupBox {
        val w = width.coerceIn(minOf(minWidth, areaWidth), areaWidth)
        val h = height.coerceIn(minOf(minWidth + bar, areaHeight), areaHeight)
        return PopupBox(x.coerceIn(0, areaWidth - w), y.coerceIn(0, areaHeight - h), w, h)
    }

    companion object {
        /** The [index]-th popup: phone-shaped, a third of the short side wide, each a little lower than the last. */
        fun initial(areaWidth: Int, areaHeight: Int, displayWidth: Int, displayHeight: Int, bar: Int, index: Int): PopupBox {
            val short = minOf(areaWidth, areaHeight)
            val w = (short * 0.42f).roundToInt()
            val ratio = if (displayWidth > 0 && displayHeight > 0) displayHeight.toFloat() / displayWidth else 2f
            val h = (w * ratio).roundToInt() + bar
            return PopupBox(areaWidth - w - bar / 2 - index * bar, bar * 2 + index * bar, w, h).within(areaWidth, areaHeight, bar * 5, bar)
        }
    }
}

/** Hidden screens shown in floating windows over other apps, one per screen. Main thread only, except [shown]. */
internal object HiddenScreenPopups {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windows = linkedMapOf<String, Window>()
    private val _shown = MutableStateFlow<Set<String>>(emptySet())
    val shown: StateFlow<Set<String>> = _shown.asStateFlow()
    /** Screens shown in full screen inside the app. */
    val fullScreen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether the user has [owner]'s screen in front in a window of its own. */
    fun watched(owner: String): Boolean = owner in shown.value || owner in fullScreen

    /** Pops [owner]'s screen out. Without the permission to draw over apps, its settings page opens instead. */
    fun show(context: Context, owner: String, title: String, bound: HiddenScreen? = null) {
        val app = context.applicationContext
        scope.launch {
            if (!Overlay.canDraw(app) && !withContext(Dispatchers.IO) { Overlay.grantPrivileged(app) }) {
                runCatching { context.startActivity(Overlay.permissionIntent(app)) }
                return@launch
            }
            val screen = bound ?: DesktopHosts.hidden()?.hiddenScreens()?.firstOrNull { it.owner == owner } ?: return@launch
            windows[owner]?.let { if (it.screen === screen) return@launch else windows.remove(owner)?.remove() }
            runCatching { windows[owner] = Window(app, screen, title, screen.width, screen.height, windows.size) }
                .onFailure { android.util.Log.w("BackstageHiddenPopup", "Popup refused", it) }
            _shown.update { windows.keys.toSet() }
        }
    }

    fun hide(owner: String) {
        scope.launch {
            windows.remove(owner)?.remove()
            _shown.update { windows.keys.toSet() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private class Window(app: Context, val screen: HiddenScreen, title: String, displayWidth: Int, displayHeight: Int, index: Int) {
        private val owner = screen.owner
        private val context: Context = app.createWindowContext(
            app.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        private val manager = context.getSystemService(WindowManager::class.java)
        private val density = context.resources.displayMetrics.density
        private val bar = (36 * density).roundToInt()
        private var box = area().let { (w, h) -> PopupBox.initial(w, h, displayWidth, displayHeight, bar, index) }
        private var full = false
        private val params = WindowManager.LayoutParams(box.width, box.height, box.x, box.y,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.title = "Backstage hidden screen"
        }
        private val root = object : LinearLayout(context) {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
                super.onConfigurationChanged(newConfig)
                // Folding, unfolding and rotating change the space there is.
                post { place() }
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
            background = GradientDrawable().apply { setColor(Color.rgb(32, 33, 36)); cornerRadius = 12 * density }
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = title
                    setTextColor(Color.WHITE)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding((10 * density).roundToInt(), 0, 0, 0)
                    contentDescription = "$title. Drag to move"
                    gravity = Gravity.CENTER_VERTICAL
                    setOnTouchListener(Drag { start, dx, dy -> start.copy(x = start.x + dx, y = start.y + dy) })
                }, LinearLayout.LayoutParams(0, bar, 1f))
                addView(button("\u2190", "Back") { back() })
                addView(button("\u2922", "Full screen") { full = !full; place() })
                addView(button("\u25E2", "Drag to resize") {}.apply {
                    setOnTouchListener(Drag { start, dx, dy ->
                        // The bar is at the top: dragging down and outwards makes the window larger.
                        start.copy(width = start.width + dx, height = start.height + dy)
                    })
                })
                addView(button("\u2715", "Close the pop-out") { hide(owner) })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, bar))
            addView(HiddenScreenView(context, owner, screen) { gone() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        init { manager.addView(root, params) }

        fun remove() { runCatching { manager.removeViewImmediate(root) } }

        private fun area(): Pair<Int, Int> = manager.currentWindowMetrics.let { metrics ->
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars() or
                android.view.WindowInsets.Type.displayCutout())
            (metrics.bounds.width() - insets.left - insets.right) to (metrics.bounds.height() - insets.top - insets.bottom)
        }

        private fun button(sign: String, label: String, action: () -> Unit) = TextView(context).apply {
            text = sign
            contentDescription = label
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(bar, bar)
            setOnClickListener { action() }
        }

        /** The screen closed: only this window goes, not one that has taken its place. */
        private fun gone() { if (windows[owner] === this) hide(owner) }

        private fun back() {
            scope.launch(Dispatchers.IO) {
                runCatching { screen.key(KeyEvent.KEYCODE_BACK) }
            }
        }

        private fun place() {
            val (w, h) = area()
            val at = if (full) PopupBox(0, 0, w, h) else box.within(w, h, bar * 5, bar).also { box = it }
            params.x = at.x; params.y = at.y; params.width = at.width; params.height = at.height
            runCatching { manager.updateViewLayout(root, params) }
        }

        private inner class Drag(private val move: (PopupBox, Int, Int) -> PopupBox) : View.OnTouchListener {
            private var start = box
            private var x = 0f
            private var y = 0f
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { start = box; x = e.rawX; y = e.rawY }
                    MotionEvent.ACTION_MOVE -> if (!full) {
                        box = move(start, (e.rawX - x).roundToInt(), (e.rawY - y).roundToInt())
                        place()
                    }
                }
                return true
            }
        }
    }
}
