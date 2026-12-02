package com.eggman.backstage.cursor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import com.eggman.backstage.a11y.AgentAccessibility
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One accessibility overlay per display draws the cursors of all owners on that display. The window takes neither
 * touches nor focus, is excluded from accessibility listings, and is hidden during capture.
 */
class CursorOverlay(private val app: Context) : CursorSink {
    private val main = Handler(Looper.getMainLooper())
    private val windows = HashMap<Int, Pair<WindowManager, CursorView>>()
    // Capture visibility belongs to the display even if its overlay window is removed and recreated.
    private val captureDepths = HashMap<Int, Int>()

    override fun animatorScale(): Float =
        runCatching { Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)

    override fun render(state: CursorState) {
        main.post { apply(state) }
    }

    private fun apply(state: CursorState) {
        val visible = state.visible
        // A hidden state can omit the display ID, so locate the owner across displays.
        for (displayId in windows.keys.filter { !visible || it != state.displayId }) {
            val view = windows.getValue(displayId).second
            view.removeCursor(state.owner)
            if (!view.hasCursors) remove(displayId)
        }
        if (!visible) return
        val view = windows[state.displayId]?.second ?: add(state.displayId) ?: return
        val scale = animatorScale()
        view.show(state, CursorTiming.glideMs(scale), CursorTiming.animate(scale))
    }

    private fun add(displayId: Int): CursorView? = runCatching {
        val service = AgentAccessibility.instance?.service ?: return null
        val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(displayId) ?: return null
        // The accessibility service's display context carries its window token: overlays on any display it can see.
        val wm = service.createDisplayContext(display).getSystemService(WindowManager::class.java) ?: return null
        val size = Point().also { @Suppress("DEPRECATION") display.getRealSize(it) }
        val view = CursorView(service, size.x, size.y)
        if (displayId in captureDepths) view.visibility = View.INVISIBLE
        wm.addView(view, layoutParams())
        windows[displayId] = wm to view
        view
    }.getOrNull()

    private fun remove(displayId: Int) {
        val (wm, view) = windows.remove(displayId) ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    override suspend fun hideForCapture(displayId: Int) {
        val done = CompletableDeferred<Unit>()
        main.post {
            captureDepths[displayId] = captureDepths.getOrDefault(displayId, 0) + 1
            val view = windows[displayId]?.second
            if (view == null) done.complete(Unit) else {
                view.visibility = View.INVISIBLE
                // Two frames: the invisible state has reached the display's surface before the capture.
                view.postOnAnimation { view.postOnAnimation { done.complete(Unit) } }
            }
        }
        withTimeoutOrNull(250) { done.await() }
        delay(16)
    }

    override fun restoreAfterCapture(displayId: Int) {
        main.post {
            val depth = captureDepths[displayId] ?: return@post
            if (depth > 1) {
                captureDepths[displayId] = depth - 1
            } else {
                captureDepths.remove(displayId)
                windows[displayId]?.second?.visibility = View.VISIBLE
            }
        }
    }

    companion object {
        /** Full display, never touchable or focusable, drawn over everything, translucent. */
        fun layoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "Backstage cursor"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

        const val VIOLET = 0xFF5B3CC4.toInt()
    }
}

/** Draws each owner's pointer, action effect, and label, using the fastest redraw rate any cursor needs. */
internal class CursorView(context: Context, private val displayWidth: Int, private val displayHeight: Int) : View(context) {
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.5f * density; strokeJoin = Paint.Join.ROUND }
    private val effect = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * density; strokeCap = Paint.Cap.ROUND }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * density }
    private val ease = DecelerateInterpolator()

    private data class CursorAnimation(
        val state: CursorState,
        val from: CursorPoint?,
        val shownAt: Long,
        val glideMs: Long,
        val animated: Boolean,
    )

    private enum class Redraw { NONE, IDLE, VSYNC }

    private val cursors = LinkedHashMap<String, CursorAnimation>()
    val hasCursors: Boolean get() = cursors.isNotEmpty()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isClickable = false
        isFocusable = false
    }

    fun show(next: CursorState, glide: Long, animate: Boolean) {
        val now = SystemClock.uptimeMillis()
        val from = cursors[next.owner]?.let { current(it, now) } ?: next.at
        cursors[next.owner] = CursorAnimation(next, from, now, glide, animate)
        invalidate()
    }

    fun removeCursor(owner: String) {
        if (cursors.remove(owner) != null) invalidate()
    }

    private fun map(p: CursorPoint) = CursorGeometry.toOverlay(p, displayWidth, displayHeight, width, height)

    /** The pointer glides from its starting position to the target, then follows any swipe path. */
    private fun current(cursor: CursorAnimation, now: Long): CursorPoint? {
        val (state, from, shownAt, glideMs, animated) = cursor
        val target = state.at ?: return null
        val start = from ?: target
        val t = now - shownAt
        if (!animated || glideMs <= 0 || t >= glideMs) {
            if (state.action == CursorAction.SWIPE && state.path.size == 2 && animated) {
                val f = ((t - glideMs).toFloat() / state.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)
                val (a, b) = state.path
                return CursorPoint(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
            }
            return if (state.action == CursorAction.SWIPE && !animated) state.path.lastOrNull() ?: target else target
        }
        val f = ease.getInterpolation(t.toFloat() / glideMs)
        return CursorPoint(start.x + (target.x - start.x) * f, start.y + (target.y - start.y) * f)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        var redraw = Redraw.NONE
        for ((owner, cursor) in cursors) {
            if (owner.isNotEmpty()) redraw = maxOf(redraw, drawCursor(canvas, cursor, now))
        }
        cursors[""]?.let { redraw = maxOf(redraw, drawCursor(canvas, it, now)) }
        when (redraw) {
            Redraw.VSYNC -> postInvalidateOnAnimation()
            Redraw.IDLE -> postInvalidateDelayed(83L)
            Redraw.NONE -> Unit
        }
    }

    private fun drawCursor(canvas: Canvas, cursor: CursorAnimation, now: Long): Redraw {
        val raw = current(cursor, now) ?: return Redraw.NONE
        val (state, _, shownAt, glideMs, animated) = cursor
        val p = map(raw)
        val elapsed = now - shownAt
        val since = elapsed - glideMs
        val tint = state.color?.takeIf { state.owner.isNotEmpty() }
        val color = tint ?: CursorOverlay.VIOLET
        val alpha = Color.alpha(color)
        val idleTime = if (tint == null) now else elapsed
        fill.color = color
        effect.color = color
        var moving = animated && elapsed < glideMs
        // Typing and thinking redraw at about 12 fps.
        var idleAnim = false
        when (state.action) {
            CursorAction.TAP -> if (since >= 0) {
                val f = if (animated) (since / 350f).coerceIn(0f, 1f) else 1f
                effect.alpha = (255 * (1 - f)).toInt().coerceAtLeast(if (animated) 0 else 160) * alpha / 255
                canvas.drawCircle(p.x, p.y, (10 + 22 * f) * density, effect)
                moving = moving || f < 1f
            }
            CursorAction.LONG_PRESS -> {
                val f = if (!animated) 1f else (since.coerceAtLeast(0) / state.durationMs.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                effect.alpha = 230 * alpha / 255
                val r = 18 * density
                canvas.drawArc(RectF(p.x - r, p.y - r, p.x + r, p.y + r), -90f, 360f * f, false, effect)
                moving = moving || f < 1f
            }
            CursorAction.SWIPE -> if (state.path.size == 2) {
                val a = map(state.path[0])
                effect.alpha = 140 * alpha / 255
                canvas.drawLine(a.x, a.y, p.x, p.y, effect)
                moving = moving || (animated && since < state.durationMs)
            }
            CursorAction.TYPE -> {
                val on = !animated || (idleTime / 450) % 2 == 0L
                if (on) canvas.drawRect(p.x + 14 * density, p.y - 9 * density, p.x + 16 * density, p.y + 9 * density, fill)
                idleAnim = animated
            }
            CursorAction.SCROLL -> {
                effect.alpha = 220 * alpha / 255
                drawChevrons(canvas, p, state.direction ?: "down")
            }
            CursorAction.THINKING -> {
                for (i in 0 until 3) {
                    val angle = Math.toRadians((if (animated) (idleTime % 1200) * 0.3 else 0.0) + i * 120.0)
                    canvas.drawCircle(p.x + 22 * density + (6 * density * Math.cos(angle)).toFloat(), p.y - 8 * density + (6 * density * Math.sin(angle)).toFloat(), 2.5f * density, fill)
                }
                idleAnim = animated
            }
            else -> Unit
        }
        drawPointer(canvas, p)
        val label = if (tint == null) state.label else {
            val name = state.name?.takeIf { it.isNotBlank() } ?: state.owner
            state.label?.takeIf { it.isNotBlank() }?.let { "$name · $it" } ?: name
        }
        label?.let { drawLabel(canvas, p, it, tint) }
        return when {
            moving -> Redraw.VSYNC
            idleAnim -> Redraw.IDLE
            else -> Redraw.NONE
        }
    }

    private fun drawPointer(canvas: Canvas, p: CursorPoint) {
        val s = density
        val path = Path().apply {
            moveTo(p.x, p.y)
            lineTo(p.x, p.y + 20 * s)
            lineTo(p.x + 5.5f * s, p.y + 15 * s)
            lineTo(p.x + 9.5f * s, p.y + 23 * s)
            lineTo(p.x + 12.5f * s, p.y + 21.5f * s)
            lineTo(p.x + 8.5f * s, p.y + 13.5f * s)
            lineTo(p.x + 15 * s, p.y + 13.5f * s)
            close()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, outline)
    }

    private fun drawChevrons(canvas: Canvas, p: CursorPoint, direction: String) {
        val (dx, dy) = when (direction) { "up" -> 0f to -1f; "left" -> -1f to 0f; "right" -> 1f to 0f; else -> 0f to 1f }
        val s = 7 * density
        for (i in 1..2) {
            val cx = p.x + dx * (18 + 9 * i) * density
            val cy = p.y + dy * (18 + 9 * i) * density
            // A "v" pointing along (dx, dy).
            canvas.drawLine(cx - dy * s - dx * s, cy + dx * s - dy * s, cx, cy, effect)
            canvas.drawLine(cx + dy * s - dx * s, cy - dx * s - dy * s, cx, cy, effect)
        }
    }

    private fun drawLabel(canvas: Canvas, p: CursorPoint, label: String, tint: Int?) {
        val pad = 6 * density
        val caption = if (tint == null) {
            bubble.color = Color.argb(225, 30, 24, 52)
            text.color = Color.WHITE
            label
        } else {
            val background = tint or Color.BLACK
            bubble.color = background
            text.color = if (Color.luminance(background) > 0.179f) Color.BLACK else Color.WHITE
            val available = (minOf(width.toFloat(), 240 * density) - 2 * pad).coerceAtLeast(0f)
            TextUtils.ellipsize(label, text, available, TextUtils.TruncateAt.END).toString()
        }
        val w = text.measureText(caption) + 2 * pad
        val h = text.textSize + 2 * pad
        var left = p.x + 18 * density
        var top = p.y + 22 * density
        if (left + w > width) left = (p.x - w - 6 * density).coerceAtLeast(0f)
        if (top + h > height) top = (p.y - h - 6 * density).coerceAtLeast(0f)
        canvas.drawRoundRect(RectF(left, top, left + w, top + h), h / 2, h / 2, bubble)
        canvas.drawText(caption, left + pad, top + pad + text.textSize * 0.85f, text)
    }
}
