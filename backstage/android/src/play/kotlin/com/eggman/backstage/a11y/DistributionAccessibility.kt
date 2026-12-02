package com.eggman.backstage.a11y

/**
 * The Play build's agent has no screen access: the app's one accessibility service runs the desktop engine only and is
 * never handed to the agent, so readiness needs only an AI provider ([status] marks the build as screenless).
 */
internal object DistributionAccessibility {
    const val NO_SCREEN = "This build's agent answers and uses its own tools; it does not read or operate screens."
    val status: String get() = NO_SCREEN
    val hostAvailable = false
    fun gaps(): List<String> = emptyList()
}
