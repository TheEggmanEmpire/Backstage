package com.eggman.backstage.a11y

internal object DistributionAccessibility {
    val status: String? get() = null
    val hostAvailable: Boolean get() = AccessibilityBridge.hostComponent() != null
    fun gaps(): List<String> = AccessibilityBridge.currentGaps()
}
