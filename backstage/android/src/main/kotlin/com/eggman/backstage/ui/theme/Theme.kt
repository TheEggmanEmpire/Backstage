package com.eggman.backstage.ui.theme

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.ColorDrawable
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** The app-wide Appearance setting (system, light or dark), which the Flutter pages store. */
internal object ThemeMode {
    const val PREFERENCES = "FlutterSharedPreferences"
    const val KEY = "flutter.theme_mode"

    fun read(preferences: SharedPreferences): String? = runCatching { preferences.getString(KEY, null) }.getOrNull()

    /** Anything but an explicit choice follows the system. */
    fun isDark(mode: String?, systemDark: Boolean): Boolean = when (mode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }
}

private val BackstageTypography = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontSize = 34.sp, lineHeight = 39.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        headlineMedium = headlineMedium.copy(fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp),
        headlineSmall = headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 19.sp),
        labelLarge = labelLarge.copy(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
    )
}

/** Text fields use extraSmall, cards medium, dialogs and sheets extraLarge. */
private val BackstageShapes = Shapes(extraSmall = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp))

@Composable
private fun rememberThemeMode(): String? {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences(ThemeMode.PREFERENCES, Context.MODE_PRIVATE) }
    var mode by remember(preferences) { mutableStateOf(ThemeMode.read(preferences)) }
    DisposableEffect(preferences) {
        // SharedPreferences holds its listeners weakly: onDispose keeps this one alive.
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            if (key == null || key == ThemeMode.KEY) mode = ThemeMode.read(changed)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        mode = ThemeMode.read(preferences)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return mode
}

/**
 * The look every Compose screen shares with the Flutter pages: the system's Material You colours, the app-wide
 * light/dark choice, the same type scale and corner radii, and the expressive motion.
 *
 * Sets the default content colour ([LocalContentColor] = onSurface) so icons
 * and text outside a Scaffold/Surface (the chat sheet over other apps, the bubble)
 * use the theme's light-on-dark or dark-on-light colour, like the Send icon.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun BackstageTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (ThemeMode.isDark(rememberThemeMode(), isSystemInDarkTheme())) dynamicDarkColorScheme(context)
    else dynamicLightColorScheme(context)
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = BackstageTypography, shapes = BackstageShapes) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}

/**
 * For activities that fill the screen: the window background and the system bar icons follow the theme, which can differ
 * from the system's own light/dark setting.
 */
@Composable
internal fun MatchSystemBars() {
    val window = LocalActivity.current?.window ?: return
    val surface = MaterialTheme.colorScheme.surface
    SideEffect {
        window.setBackgroundDrawable(ColorDrawable(surface.toArgb()))
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = surface.luminance() > 0.5f
            isAppearanceLightNavigationBars = surface.luminance() > 0.5f
        }
    }
}
