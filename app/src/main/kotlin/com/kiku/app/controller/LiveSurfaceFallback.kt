package com.kiku.app.controller

/**
 * What the reader can still use when the floating window is not visible. The policy is pure so the parent can
 * apply it from its session adapter without importing any overlay class.
 *
 * When neither the overlay nor the notification is usable and Kiku is not visible, the parent must bring the
 * controls forward ([requiresForeground]) and treat the session as unsafe to leave running unattended
 * ([shouldPause]). It must not silently leave a recording with no visible control.
 */
enum class LiveSurfaceFallback { NONE, IN_APP, NOTIFICATION, REQUIRES_FOREGROUND }

data class LiveSurfaceFallbackDecision(
    val fallback: LiveSurfaceFallback,
    val requiresForeground: Boolean = false,
    val shouldPause: Boolean = false
)

fun decideLiveSurfaceFallback(
    state: LiveSurfaceState,
    overlayWindowVisible: Boolean
): LiveSurfaceFallbackDecision {
    if (!state.isCaptureActive) return LiveSurfaceFallbackDecision(LiveSurfaceFallback.NONE)
    if (overlayWindowVisible) return LiveSurfaceFallbackDecision(LiveSurfaceFallback.NONE)
    if (state.appVisible) return LiveSurfaceFallbackDecision(LiveSurfaceFallback.IN_APP)
    if (state.notificationAvailable) return LiveSurfaceFallbackDecision(LiveSurfaceFallback.NOTIFICATION)
    return LiveSurfaceFallbackDecision(
        fallback = LiveSurfaceFallback.REQUIRES_FOREGROUND,
        requiresForeground = true,
        shouldPause = true
    )
}
