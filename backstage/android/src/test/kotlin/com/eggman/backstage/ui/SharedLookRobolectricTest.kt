package com.eggman.backstage.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import com.eggman.backstage.ui.theme.BackstageTheme
import com.eggman.backstage.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The theme that the Compose screens share with the Flutter pages. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class SharedLookRobolectricTest {
    @get:Rule val compose = createComposeRule()

    private val preferences get() = RuntimeEnvironment.getApplication()
        .getSharedPreferences(ThemeMode.PREFERENCES, Context.MODE_PRIVATE)

    private fun choose(mode: String) {
        preferences.edit().putString(ThemeMode.KEY, mode).commit()
        compose.waitForIdle()
    }

    @Test fun onlyAnExplicitChoiceOverridesTheSystem() {
        for (system in listOf(true, false)) {
            assertTrue(ThemeMode.isDark("dark", system))
            assertFalse(ThemeMode.isDark("light", system))
            for (mode in listOf(null, "system", "other")) assertEquals(system, ThemeMode.isDark(mode, system))
        }
    }

    @Test fun aVisibleScreenFollowsTheAppsAppearanceSetting() {
        var surface = Color.Unspecified
        compose.setContent { BackstageTheme { surface = MaterialTheme.colorScheme.surface } }
        compose.waitForIdle()
        assertTrue(surface.luminance() > 0.5f)
        choose("dark")
        assertTrue(surface.luminance() < 0.5f)
        choose("light")
        assertTrue(surface.luminance() > 0.5f)
    }

    @Test fun aValueOfAnotherTypeCountsAsNoChoice() {
        preferences.edit().putInt(ThemeMode.KEY, 1).commit()
        assertEquals(null, ThemeMode.read(preferences))
    }
}
