package com.eggman.backstage.ui.theme

import android.app.Activity
import android.content.res.Configuration
import android.view.WindowManager
import androidx.core.view.WindowCompat

/**
 * Draws the activity behind the system bars and display cutouts; its content keeps clear of them with window insets.
 * The theme makes the bars transparent.
 */
internal fun Activity.fillScreen() {
    window.setDecorFitsSystemWindows(false)
    window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    val light = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
    WindowCompat.getInsetsController(window, window.decorView).run {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
}
