package com.kiku.app.controller

/**
 * The single visibility decision for the floating window: opt-in preference, active capture, no injected
 * denial, real special access, and an unlocked device. It is pure so the rule can be tested without a window,
 * a phone or a permission grant.
 */
fun shouldShowFloatingWindow(
    state: LiveSurfaceState,
    canDrawOverlays: Boolean,
    keyguardLocked: Boolean,
): Boolean =
    state.floatingControlsEnabled &&
        state.isCaptureActive &&
        state.overlayAccess != SurfaceAccess.DENIED &&
        canDrawOverlays &&
        !keyguardLocked
