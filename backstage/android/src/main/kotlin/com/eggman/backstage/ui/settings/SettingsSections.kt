package com.eggman.backstage.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.eggman.backstage.ui.Section

private val LocalSettingsPage = staticCompositionLocalOf<SettingsGroup?> { null }

@Composable
internal fun SettingsPage(group: SettingsGroup, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalSettingsPage provides group, content = content)

/** A card of a settings page. It leaves out a title that only repeats the page's own. */
@Composable
internal fun SettingsSection(title: String, subtitle: String? = null, content: @Composable () -> Unit) =
    Section(title.takeIf { it != LocalSettingsPage.current?.title }, subtitle, content)
