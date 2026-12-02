package com.eggman.backstage.ui.settings

import androidx.compose.runtime.Composable

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun AccessibilitySection(store: BackstageSettingsStore) {
    SettingsSection("Device permissions", "Choose which Android permissions to grant to Backstage.") {
        com.eggman.backstage.ui.onboarding.PlayPermissionChecklist()
    }
}
