package com.eggman.backstage.ui.hidden

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import com.eggman.backstage.agent.AgentScreens
import com.eggman.backstage.host.DesktopHosts
import com.eggman.backstage.host.HiddenScreen
import com.eggman.backstage.host.PlayerFit
import com.eggman.backstage.host.hidden
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The live picture of [owner]'s per-app screen ([bound], or the first one seen), fitted into the view on black. Touches on the picture go to the app on
 * that screen. Frames are read only while the view is on screen and only when the display drew something new.
 */
@SuppressLint("ViewConstructor")
class HiddenScreenView(
    context: Context,
    private val owner: String,
    /** Stays with this screen: a later one under the same name never appears under this view's title. */
    @Volatile private var bound: HiddenScreen? = null,
    private val onClosed: () -> Unit = {},
) : View(context) {
    private class Touch(val display: Int, val action: Int, val x: Float, val y: Float)

    private var scope: CoroutineScope? = null
    private var frame: Bitmap? = null
    /** The display [frame] came from: touches on it never reach a display that has replaced it. */
    private var frameDisplay = 0
    private var displayWidth = 0
    private var displayHeight = 0
    private var picture = PlayerFit.Rect(0, 0, 0, 0)
    private var touching = false
    private var touches = Channel<Touch>(Channel.UNLIMITED)
    private val target = Rect()
    private val visible = Rect()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.LTGRAY
        textAlign = Paint.Align.CENTER
        textSize = 13 * resources.displayMetrics.scaledDensity
    }

    /** Marks the screen an agent works on. */
    private val agentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AGENT_BLUE
        style = Paint.Style.STROKE
        strokeWidth = 3 * resources.displayMetrics.density
    }
    private var agentWorking = false

    init { contentDescription = "Live per-app screen" }

    private fun screen(): HiddenScreen? = (bound
        ?: DesktopHosts.hidden()?.hiddenScreens()?.firstOrNull { it.owner == owner }?.also { bound = it })?.takeIf { it.open }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val running = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        val queue = Channel<Touch>(Channel.UNLIMITED).also { touches = it }
        running.launch { showFrames() }
        // One consumer keeps the finger's steps in order.
        running.launch(Dispatchers.IO) {
            var down: Touch? = null
            suspend fun send(t: Touch) { runCatching { screen()?.userTouch(t.display, t.action, t.x, t.y) } }
            try {
                for (t in queue) {
                    down = t
                    send(t)
                    // A step that was interrupted on its way counts as not delivered.
                    if ((t.action == PlayerFit.UP || t.action == PlayerFit.CANCEL) && isActive) down = null
                }
            } finally {
                // The view went away under the finger: the app must not be left with a finger held down.
                down?.let { withContext(NonCancellable) { send(Touch(it.display, PlayerFit.CANCEL, it.x, it.y)) } }
            }
        }
    }

    override fun onDetachedFromWindow() {
        scope?.cancel()
        scope = null
        touches.close()
        frame = null
        super.onDetachedFromWindow()
    }

    private suspend fun showFrames() {
        var shown = -1L
        var shownSide = 0
        var missing = 0
        while (true) {
            // Scrolled out of sight counts as not shown.
            if (!isShown || width == 0 || !getGlobalVisibleRect(visible)) { delay(200); continue }
            val screen = withContext(Dispatchers.IO) { screen() }
            if (screen == null) {
                // A screen that is being replaced is back at once.
                if (++missing >= 10) { frame = null; invalidate(); onClosed(); missing = 0 }
                delay(200)
                continue
            }
            missing = 0
            val working = AgentScreens.working(screen.owner)
            if (working != agentWorking) { agentWorking = working; invalidate() }
            val display = screen.displayId
            if (display != frameDisplay) {
                frameDisplay = display
                frame = null
                touching = false
                shown = -1L
                invalidate()
            }
            val side = maxOf(width, height)
            val serial = screen.frameSerial
            if (serial != shown || side != shownSide) {
                val next = withContext(Dispatchers.IO) { runCatching { screen.captureFrame(side) }.getOrNull() }
                if (screen.displayId != display) continue
                displayWidth = screen.width
                displayHeight = screen.height
                if (next != null) { frame = next; shown = serial; shownSide = side }
                invalidate()
            }
            delay(if (touching) ACTIVE_MS else IDLE_MS)
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val bitmap = frame
        if (bitmap == null) {
            val lines = if (textPaint.measureText(EMPTY.joinToString(" ")) <= width) listOf(EMPTY.joinToString(" ")) else EMPTY
            lines.forEachIndexed { i, line -> canvas.drawText(line, width / 2f, height / 2f + i * textPaint.fontSpacing, textPaint) }
            return
        }
        picture = PlayerFit.fit(width, height, displayWidth, displayHeight)
        target.set(picture.left, picture.top, picture.right, picture.bottom)
        canvas.drawBitmap(bitmap, null, target, paint)
        if (agentWorking) {
            val half = agentPaint.strokeWidth / 2
            canvas.drawRect(target.left + half, target.top + half, target.right - half, target.bottom - half, agentPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> PlayerFit.DOWN
            MotionEvent.ACTION_MOVE -> PlayerFit.MOVE
            MotionEvent.ACTION_UP -> PlayerFit.UP
            // One finger only: a second one ends the gesture instead of dragging to where it lands.
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> PlayerFit.CANCEL
            else -> return touching
        }
        if (action == PlayerFit.DOWN) {
            if (frame == null || PlayerFit.toDesktop(event.x, event.y, picture, displayWidth, displayHeight) == null) return false
            touching = true
            parent?.requestDisallowInterceptTouchEvent(true)
        } else if (!touching) return false
        PlayerFit.toDesktop(event.x, event.y, picture, displayWidth, displayHeight, clamp = true)
            ?.let { (x, y) -> touches.trySend(Touch(frameDisplay, action, x, y)) }
        if (action == PlayerFit.UP || action == PlayerFit.CANCEL) touching = false
        return true
    }

    companion object {
        /** Frame around a screen an agent works on. */
        val AGENT_BLUE = Color.rgb(47, 128, 255)
        private const val ACTIVE_MS = 50L
        private const val IDLE_MS = 120L
        /** One line, or two in a narrow picture. */
        private val EMPTY = listOf("Waiting for", "a picture")
    }
}
