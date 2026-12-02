package com.eggman.backstage.ui.settings

import androidx.compose.runtime.Composable

/** The Play build has no shell, skill-script, accessibility or OMP settings. */
@Composable
internal fun availableCompanionSettings(): Set<CompanionSetting> = emptySet()
