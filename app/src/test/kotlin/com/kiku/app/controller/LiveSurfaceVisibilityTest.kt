package com.kiku.app.controller

import com.kiku.core.SessionPhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSurfaceVisibilityTest {
    private val visible =
        LiveSurfaceState(
            sessionId = "session-a",
            phase = SessionPhase.RECORDING,
            floatingControlsEnabled = true,
            overlayAccess = SurfaceAccess.GRANTED,
        )

    @Test
    fun `all five conditions are required`() {
        assertTrue(shouldShowFloatingWindow(visible, canDrawOverlays = true, keyguardLocked = false))
        assertFalse(shouldShowFloatingWindow(visible.copy(floatingControlsEnabled = false), true, false))
        assertFalse(shouldShowFloatingWindow(visible.copy(phase = SessionPhase.IDLE), true, false))
        assertFalse(shouldShowFloatingWindow(visible.copy(overlayAccess = SurfaceAccess.DENIED), true, false))
        assertFalse(shouldShowFloatingWindow(visible, canDrawOverlays = false, keyguardLocked = false))
        assertFalse(shouldShowFloatingWindow(visible, canDrawOverlays = true, keyguardLocked = true))
    }

    @Test
    fun `an unchecked permission is not a grant but the real check decides it`() {
        val unchecked = visible.copy(overlayAccess = SurfaceAccess.NOT_CHECKED)
        assertFalse(shouldShowFloatingWindow(unchecked, canDrawOverlays = false, keyguardLocked = false))
        assertTrue(shouldShowFloatingWindow(unchecked, canDrawOverlays = true, keyguardLocked = false))
    }

    @Test
    fun `paused recording remains active for controls`() {
        val paused = visible.copy(paused = true)
        assertTrue(shouldShowFloatingWindow(paused, canDrawOverlays = true, keyguardLocked = false))
    }
}
