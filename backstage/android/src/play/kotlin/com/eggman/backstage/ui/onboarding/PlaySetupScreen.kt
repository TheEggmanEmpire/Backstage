package com.eggman.backstage.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Suppress("UNUSED_PARAMETER")
@Composable
fun SetupScreen(onOpenSettings: () -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    OnboardingWizard(onDone = onDone, modifier = modifier)
}
