package moe.n4tsu.dextop

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import com.eggman.backstage.a11y.DesktopAccessibilityRelay

internal object BackstageDesktopInput : MirrorService.Backstage.DesktopInput {
    override fun attach(
        context: Context,
        onKey: (KeyEvent, Long) -> Boolean,
        onMotion: (MotionEvent) -> Unit,
        onWindowsChanged: (Int) -> Unit,
    ): AutoCloseable = DesktopAccessibilityRelay.attach(context, onKey, onMotion, onWindowsChanged)

    override fun windows(displayId: Int) = DesktopAccessibilityRelay.windows(displayId)

    override fun globalAction(action: Int) = DesktopAccessibilityRelay.globalAction(action)

    override fun setMouseEnabled(enabled: Boolean) = DesktopAccessibilityRelay.setMouseEnabled(enabled)
}
