package com.kiku.app.overlay

import com.kiku.app.controller.LiveSurfaceFallbackDecision

/** Why the floating window is absent. The parent uses this to keep a notification or in-app control alive. */
enum class OverlayUnavailableReason {
    PERMISSION_MISSING,
    PERMISSION_REVOKED,
    WINDOW_FAILED,
    CONTROLS_UNAVAILABLE
}

sealed interface OverlayHostEvent {
    data object Attached : OverlayHostEvent

    data class Unavailable(
        val reason: OverlayUnavailableReason,
        val fallback: LiveSurfaceFallbackDecision
    ) : OverlayHostEvent

    data object Detached : OverlayHostEvent
}

fun interface OverlayHostListener {
    fun onEvent(event: OverlayHostEvent)
}
