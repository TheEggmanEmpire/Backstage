package com.eggman.backstage.a11y

import android.content.Context
import android.graphics.Rect
import android.view.KeyEvent
import android.view.MotionEvent

@Suppress("UNUSED_PARAMETER")
object DesktopAccessibilityRelay {
    fun attach(
        context: Context,
        onKey: (KeyEvent, Long) -> Boolean,
        onMotion: (MotionEvent) -> Unit,
        onWindowsChanged: (Int) -> Unit,
    ): AutoCloseable = AutoCloseable {}

    fun setMouseEnabled(enabled: Boolean) = Unit
    fun windows(displayId: Int): List<Pair<Int, Rect>> = emptyList()
    fun globalAction(action: Int): Boolean = false
}
