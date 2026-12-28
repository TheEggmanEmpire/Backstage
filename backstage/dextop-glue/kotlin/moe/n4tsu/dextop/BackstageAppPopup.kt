package moe.n4tsu.dextop

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.hardware.display.DisplayManager
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.eggman.backstage.a11y.AgentAccessibility
import com.eggman.backstage.host.AppPopup
import com.eggman.backstage.host.AppPopupActions
import com.eggman.backstage.host.AppPopupResize
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.ui.hidden.HiddenScreenView
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A popped-out per-app screen. It is handled like the desktop's popup and shares its geometry, sizes, icons and shape
 * setting (MirrorServiceBackstage.kt): grip on top with a resize handle in both corners, two-finger resize, snapping, and the button row along the bottom: background, chat, open Backstage, full screen, close.
 * Main thread only.
 */
internal class BackstageAppPopup(
    app: Context,
    private val screen: HiddenScreen,
    private val content: View,
    private val actions: AppPopupActions,
    index: Int,
) : AppPopup {
    private val context: Context = app.createWindowContext(
        app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null,
    )
    private val manager = context.getSystemService(WindowManager::class.java)
    private val prefs = app.getSharedPreferences(BackstageUi.PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var circle = shapeIsCircle()
    /** Where the user put the window; it shows elsewhere only while the keyboard or the chat panel is in the way. */
    private var home = initialTile(index)
    private var shown = home
    private var obstacleTop: Int? = null
    private var circleTouch: BackstageCircleTouchRegion? = null
    private val params = WindowManager.LayoutParams(
        home.width, home.height, home.x, home.y,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        setFitInsetsIgnoringVisibility(true)
        title = "Backstage per-app screen"
    }
    private val chrome = Chrome()

    init {
        chrome.applyShape()
        manager.addView(chrome, params)
        reportPlace()
        updateCircleTouch()
        scope.launch { watch() }
    }

    private var removed = false

    override fun remove() {
        removed = true
        scope.cancel()
        MirrorService.Backstage.setAppPopup(this, null)
        chrome.cancelTouch()
        circleTouch?.remove()
        circleTouch = null
        runCatching { manager.removeViewImmediate(chrome) }
        // The content belongs to one window only.
        chrome.removeView(content)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun shapeIsCircle() = MirrorService.Backstage.miniShape(context) == MirrorService.Backstage.SHAPE_CIRCLE

    private fun area(): BackstageMiniGeometry.Area {
        val metrics = manager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val bounds = metrics.bounds
        return BackstageMiniGeometry.Area(
            bounds.left + insets.left, bounds.top + insets.top, bounds.right - insets.right, bounds.bottom - insets.bottom,
        )
    }

    private fun spec() = BackstageMiniGeometry.Spec(
        desktopWidth = if (circle) 1 else screen.width,
        desktopHeight = if (circle) 1 else screen.height,
        chromeHeight = if (circle) 0 else dp(BackstageUi.GRIP_DP),
        margin = dp(BackstageUi.MARGIN_DP),
        minWidth = dp(if (circle) BackstageUi.MIN_CIRCLE_DP else MIN_WIDTH_DP),
        snapDistance = dp(BackstageUi.SNAP_DP),
    )

    /** Where the last window was left; each further one a little beside it, so none covers another completely. */
    private fun initialTile(index: Int): BackstageMiniGeometry.Tile {
        val area = area()
        val spec = spec()
        val chosen = com.eggman.backstage.data.Settings(context).appPopupSize.fraction
        val last = BackstageMiniGeometry.restore(
            prefs.getFloat(KEY_X, 1f), prefs.getFloat(KEY_Y, 1f),
            chosen ?: prefs.getFloat(KEY_WIDTH, DEFAULT_WIDTH_FRACTION), area, spec,
        )
        val step = index * dp(BackstageUi.BUTTON_DP)
        val inward = if (last.x + last.width / 2 > (area.left + area.right) / 2) -step else step
        return BackstageMiniGeometry.clampPosition(last.copy(x = last.x + inward, y = last.y - step), area, spec.margin)
    }

    private fun persist(tile: BackstageMiniGeometry.Tile) {
        val (x, y, width) = BackstageMiniGeometry.persistable(tile, area())
        prefs.edit().putFloat(KEY_X, x).putFloat(KEY_Y, y).putFloat(KEY_WIDTH, width).apply()
    }

    /** Keeps clear of the phone keyboard and the chat panel, and follows the shape setting and the agent's status. */
    private suspend fun watch() {
        while (true) {
            val top = withContext(Dispatchers.Default) { readObstacleTop() }
            chrome.setStatus(MirrorService.Backstage.miniStatus.takeIf { actions.mainAgentWorking })
            chrome.setAgentWorking(actions.agentWorking)
            if (!chrome.gestureActive()) {
                if (shapeIsCircle() != circle) {
                    circle = !circle
                    chrome.applyShape()
                    updateCircleTouch()
                    chrome.reclamp()
                }
                if (top != obstacleTop) {
                    obstacleTop = top
                    layout()
                }
            }
            delay(WATCH_MS)
        }
    }

    private fun readObstacleTop(): Int? = runCatching {
        val windows = AgentAccessibility.instance?.service?.windowsOnAllDisplays?.get(Display.DEFAULT_DISPLAY).orEmpty().map {
            val bounds = Rect().also(it::getBoundsInScreen)
            BackstageMiniObstacles.Window(it.type, bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
        BackstageMiniObstacles.from(windows, manager.maximumWindowMetrics.bounds.height(), MirrorService.Backstage.miniPanelTop).imeTop
    }.getOrDefault(MirrorService.Backstage.miniPanelTop)

    private fun updateCircleTouch() {
        circleTouch?.remove()
        circleTouch = if (circle) BackstageCircleTouchRegion(chrome).also { it.install() } else null
    }

    /** Shows the window at [home], or next to what covers that place; without any room it hides until there is. */
    private fun layout() {
        val free = obstacleTop?.let { BackstageMiniGeometry.avoidBottom(home, area(), spec(), it) } ?: home.takeIf { obstacleTop == null }
        show(free ?: home, visible = free != null)
    }

    private fun show(tile: BackstageMiniGeometry.Tile, visible: Boolean = true) {
        shown = tile
        params.x = tile.x
        params.y = tile.y
        params.width = tile.width
        params.height = tile.height
        params.alpha = if (visible) 1f else 0f
        params.flags = if (visible) params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        chrome.layoutContent(tile)
        runCatching { manager.updateViewLayout(chrome, params) }
        chrome.onTileMoved()
        reportPlace()
    }

    /** The desktop's popup must not take this window for system UI covering the screen. */
    private fun reportPlace() {
        // A layout pass may still be queued when the window goes.
        if (!removed) MirrorService.Backstage.setAppPopup(
            this, Rect(shown.x, shown.y, shown.x + shown.width, shown.y + shown.height), chrome.gestureActive(),
        )
    }

    @SuppressLint("ViewConstructor")
    private inner class Chrome : FrameLayout(context) {
        private val grip = dp(BackstageUi.GRIP_DP)
        private val handleSize = dp(40)
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(240, 30, 31, 34) }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) }
        private val linePaint = strokePaint(170).apply { strokeCap = Paint.Cap.ROUND }
        private val ringPaint = strokePaint(200)
        private val pill = RectF()
        private val buttonSize = dp(BackstageUi.BUTTON_DP)
        private val rowButtons: Map<Int, ImageView> = linkedMapOf(
            BackstageUi.ICON_BACKGROUND to rowButton(R.drawable.backstage_ic_headphones, "Play in background", actions::background),
            BackstageUi.ICON_CHAT to rowButton(R.drawable.backstage_ic_chat, "Chat with the agent") { MirrorService.Backstage.miniChatHandler?.run() },
            BackstageUi.ICON_APP to rowButton(R.drawable.backstage_ic_app, "Open Backstage", actions::openApp),
            BackstageUi.ICON_EXPAND to rowButton(R.drawable.backstage_ic_fullscreen, "Full screen", actions::fullScreen),
            BackstageUi.ICON_STOP to rowButton(
                R.drawable.backstage_ic_close, closeLabel(actions.agentWorking), actions::close,
            ),
        )
        private val rowIcons = BackstagePresentationPolicy.miniButtons(
            chatAvailable = MirrorService.Backstage.miniChatHandler != null, appAvailable = true,
        )
        private val caption = TextView(context).apply {
            setTextColor(Color.argb(235, 255, 255, 255))
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        private var handleOnLeft = true
        private var mode = BackstageUi.MODE_NONE
        private var start = home
        private var downX = 0f
        private var downY = 0f
        private var pinchDistance = 1f
        private var resizeFromLeft = true
        private var dragged = false

        init {
            setWillNotDraw(false)
            clipToOutline = true
            addView(content, LayoutParams(-1, -1))
            addView(caption, LayoutParams(-1, -2, Gravity.BOTTOM))
            rowButtons.values.forEach { addView(it, LayoutParams(buttonSize, buttonSize, Gravity.TOP or Gravity.START)) }
        }

        private fun strokePaint(alpha: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(alpha, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }

        private fun rowButton(glyph: Int, description: String, action: () -> Unit) = ImageView(context).apply {
            setImageResource(glyph)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = (buttonSize - dp(BackstageUi.BUTTON_GLYPH_DP)) / 2
            setPadding(pad, pad, pad, pad)
            background = InsetDrawable(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(170, 0, 0, 0))
                setStroke(dp(1), Color.argb(110, 255, 255, 255))
            }, (buttonSize - dp(BackstageUi.BUTTON_DISC_DP)) / 2)
            contentDescription = description
            isClickable = true
            isFocusable = false
            setOnClickListener { action() }
        }

        fun applyShape() {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                if (circle) shape = GradientDrawable.OVAL else cornerRadius = dp(BackstageUi.CORNER_DP).toFloat()
            }
            (caption.layoutParams as LayoutParams).gravity = if (circle) Gravity.TOP else Gravity.BOTTOM
            caption.gravity = if (circle) Gravity.CENTER_HORIZONTAL else Gravity.START
            caption.background = GradientDrawable(
                if (circle) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(170, 0, 0, 0), Color.TRANSPARENT),
            )
            if (circle) caption.setPadding(dp(24), dp(18), dp(24), dp(10)) else caption.setPadding(dp(8), dp(10), dp(8), dp(2))
            layoutContent(shown)
            onTileMoved()
            requestLayout()
        }

        /** Below the grip at the app's shape; the circle shows the centre of the app's screen. */
        fun layoutContent(tile: BackstageMiniGeometry.Tile) {
            val at = content.layoutParams as LayoutParams
            if (circle) {
                val crop = BackstageMiniGeometry.centerCrop(tile.width, tile.height, screen.width, screen.height)
                at.width = crop.contentWidth
                at.height = crop.contentHeight
                at.leftMargin = -crop.offsetX
                at.topMargin = -crop.offsetY
            } else {
                at.width = LayoutParams.MATCH_PARENT
                at.height = LayoutParams.MATCH_PARENT
                at.leftMargin = 0
                at.topMargin = grip
            }
            at.gravity = Gravity.TOP or Gravity.START
            content.layoutParams = at
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            val boxes = BackstageMiniGeometry.buttonRow(
                width, height, circle, towardLeft = handleOnLeft, count = rowIcons.size, size = buttonSize,
                gap = dp(BackstageUi.BUTTON_GAP_DP), inset = dp(BackstageUi.BUTTON_INSET_DP),
                top = if (circle) dp(BackstageUi.CIRCLE_CAPTION_DP) else grip,
            )
            val icons = BackstagePresentationPolicy.fitButtons(rowIcons, boxes.count { it != null })
            rowButtons.forEach { (icon, button) ->
                val box = icons.indexOf(icon).takeIf { it >= 0 }?.let(boxes::getOrNull)
                button.visibility = if (box == null) View.GONE else View.VISIBLE
                box?.let { button.layout(it.left, it.top, it.right, it.bottom) }
            }
            if (!circle) {
                val rowTop = boxes.filterNotNull().minOfOrNull { it.top } ?: height
                caption.layout(0, (rowTop - caption.measuredHeight).coerceAtLeast(grip), width, rowTop.coerceAtLeast(grip + caption.measuredHeight))
            }
        }

        private fun closeLabel(working: Boolean) =
            if (working) "Stop the agent and close its screen" else "Close the app and its screen"

        /** The circle cuts off the frame of the picture: there the ring turns blue. */
        fun setAgentWorking(working: Boolean) {
            val color = if (working) HiddenScreenView.AGENT_BLUE else Color.argb(200, 255, 255, 255)
            if (ringPaint.color == color) return
            ringPaint.color = color
            rowButtons.getValue(BackstageUi.ICON_STOP).contentDescription = closeLabel(working)
            invalidate()
        }

        fun setStatus(text: String?) {
            if (caption.text.toString() == text.orEmpty()) return
            caption.text = text.orEmpty()
            caption.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
        }

        /** The button row faces the screen centre. */
        fun onTileMoved() {
            val area = area()
            val onLeft = shown.x + shown.width / 2 > (area.left + area.right) / 2
            if (onLeft != handleOnLeft) {
                handleOnLeft = onLeft
                requestLayout()
            }
            invalidate()
        }

        fun reclamp() {
            val area = area()
            val spec = spec()
            home = BackstageMiniGeometry.snap(
                BackstageMiniGeometry.resizeCentered(home.x + home.width / 2, home.y + home.height / 2, home.width, area, spec), area, spec,
            )
            layout()
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            // Folding, unfolding and rotating change the space there is.
            post {
                if (removed) return@post
                if (mode != BackstageUi.MODE_BUTTON) cancelTouch()
                reclamp()
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            val w = width.toFloat()
            if (circle) {
                canvas.drawCircle(w / 2f, height / 2f, min(width, height) / 2f - ringPaint.strokeWidth / 2f, ringPaint)
                return
            }
            canvas.drawRect(0f, 0f, w, grip.toFloat(), gripPaint)
            val pillWidth = dp(36).toFloat()
            val pillHeight = dp(4).toFloat()
            val top = (grip - pillHeight) / 2f
            pill.set((w - pillWidth) / 2f, top, (w + pillWidth) / 2f, top + pillHeight)
            canvas.drawRoundRect(pill, pillHeight, pillHeight, pillPaint)
            val inset = dp(7).toFloat()
            val size = grip - 2 * inset
            canvas.drawLine(inset, inset + size, inset + size, inset, linePaint)
            canvas.drawLine(inset, inset + size * 0.45f, inset + size * 0.45f, inset, linePaint)
            val x = w - inset - size
            canvas.drawLine(x, inset, x + size, inset + size, linePaint)
            canvas.drawLine(x + size * 0.55f, inset, x + size, inset + size * 0.45f, linePaint)
        }

        fun gestureActive() = mode != BackstageUi.MODE_NONE

        private fun inHandle(x: Float, y: Float) =
            !circle && y < grip + dp(10) && min(handleSize, width / 3).let { x < it || x > width - it }

        private fun inRowButton(x: Float, y: Float) = rowButtons.values.any {
            it.visibility == View.VISIBLE && x >= it.left && x < it.right && y >= it.top && y < it.bottom
        }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) begin(event)
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2 &&
                (mode == BackstageUi.MODE_FORWARD || mode == BackstageUi.MODE_GRIP)
            ) {
                // Two fingers resize the window instead of reaching the app.
                cancelTouch()
                mode = BackstageUi.MODE_PINCH
                pinchDistance = distance(event)
                start = shown
                dragged = false
                return true
            }
            when (mode) {
                BackstageUi.MODE_BUTTON -> super.dispatchTouchEvent(event)
                BackstageUi.MODE_FORWARD -> if (event.pointerCount == 1) forward(event)
                BackstageUi.MODE_GRIP, BackstageUi.MODE_RESIZE, BackstageUi.MODE_PINCH -> when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> move(event)
                    MotionEvent.ACTION_UP -> settle()
                    // Interrupted, not decided: the window goes back to where it was.
                    MotionEvent.ACTION_CANCEL -> if (dragged) { home = start; layout() }
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                mode = BackstageUi.MODE_NONE
                reportPlace()
            }
            return true
        }

        private fun begin(event: MotionEvent) {
            dragged = false
            mode = when {
                circle && !BackstageMiniGeometry.inOval(event.x, event.y, width, height) -> BackstageUi.MODE_NONE
                inRowButton(event.x, event.y) -> BackstageUi.MODE_BUTTON
                inHandle(event.x, event.y) -> BackstageUi.MODE_RESIZE
                circle || event.y < grip -> BackstageUi.MODE_GRIP
                else -> BackstageUi.MODE_FORWARD
            }
            start = shown
            downX = event.rawX
            downY = event.rawY
            // Fixed for the whole gesture, even when the window crosses the screen centre.
            resizeFromLeft = event.x < width / 2f
        }

        private fun distance(event: MotionEvent) =
            hypot(event.getRawX(0) - event.getRawX(1), event.getRawY(0) - event.getRawY(1)).coerceAtLeast(1f)

        private fun move(event: MotionEvent) {
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            val next = when (mode) {
                BackstageUi.MODE_GRIP -> {
                    if (!dragged && hypot(dx, dy) < slop) return
                    BackstageMiniGeometry.clampPosition(
                        shown.copy(x = start.x + dx.roundToInt(), y = start.y + dy.roundToInt()), area(), 0,
                    )
                }
                BackstageUi.MODE_RESIZE -> {
                    val anchor = if (resizeFromLeft) start.x + start.width else start.x
                    val requested = AppPopupResize.width(start.width, start.height - grip, if (resizeFromLeft) -dx else dx, -dy)
                    BackstageMiniGeometry.resizeAnchored(
                        anchor, start.y + start.height, anchorOnRight = resizeFromLeft, requested, area(), spec(),
                    )
                }
                else -> {
                    if (event.pointerCount < 2) return
                    BackstageMiniGeometry.resizeCentered(
                        start.x + start.width / 2, start.y + start.height / 2,
                        (start.width * distance(event) / pinchDistance).roundToInt(), area(), spec(),
                    )
                }
            }
            dragged = true
            home = next
            show(next)
        }

        private fun settle() {
            if (!dragged) return
            home = BackstageMiniGeometry.snap(shown, area(), spec())
            persist(home)
            layout()
        }

        private fun forward(event: MotionEvent) {
            val local = MotionEvent.obtain(event)
            try {
                local.offsetLocation(-content.left.toFloat(), -content.top.toFloat())
                content.dispatchTouchEvent(local)
            } finally {
                local.recycle()
            }
        }

        /** Ends the finger's touch in the app when the gesture turns into something else. */
        fun cancelTouch() {
            if (mode == BackstageUi.MODE_FORWARD) {
                val now = android.os.SystemClock.uptimeMillis()
                val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                content.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            mode = BackstageUi.MODE_NONE
        }
    }

    private companion object {
        const val KEY_X = "app_popup_center_x"
        const val KEY_Y = "app_popup_center_y"
        const val KEY_WIDTH = "app_popup_width_fraction"
        const val WATCH_MS = 250L
        /** Three buttons fit; the row leaves out the others (BackstagePresentationPolicy.fitButtons). */
        const val MIN_WIDTH_DP = 136
        const val DEFAULT_WIDTH_FRACTION = 0.6f
    }
}
