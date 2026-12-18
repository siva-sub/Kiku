package com.kiku.app.controller

import com.kiku.core.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSurfaceFallbackTest {
    private val active = LiveSurfaceState(
        sessionId = "session-a",
        phase = SessionPhase.RECORDING,
        floatingControlsEnabled = true,
        notificationAvailable = true
    )

    @Test
    fun `inactive capture needs no fallback`() {
        val decision = decideLiveSurfaceFallback(active.copy(phase = SessionPhase.IDLE), overlayWindowVisible = false)
        assertEquals(LiveSurfaceFallback.NONE, decision.fallback)
    }

    @Test
    fun `a visible overlay is the control surface`() {
        val decision = decideLiveSurfaceFallback(active, overlayWindowVisible = true)
        assertEquals(LiveSurfaceFallback.NONE, decision.fallback)
    }

    @Test
    fun `the foreground app is preferred when the overlay is hidden`() {
        val decision = decideLiveSurfaceFallback(active.copy(appVisible = true), overlayWindowVisible = false)
        assertEquals(LiveSurfaceFallback.IN_APP, decision.fallback)
    }

    @Test
    fun `the notification is used when the app is not visible`() {
        val decision = decideLiveSurfaceFallback(active, overlayWindowVisible = false)
        assertEquals(LiveSurfaceFallback.NOTIFICATION, decision.fallback)
        assertFalse(decision.requiresForeground)
        assertFalse(decision.shouldPause)
    }

    @Test
    fun `no overlay, no notification and no app asks the parent to foreground or pause`() {
        val decision = decideLiveSurfaceFallback(
            active.copy(notificationAvailable = false, appVisible = false),
            overlayWindowVisible = false
        )
        assertEquals(LiveSurfaceFallback.REQUIRES_FOREGROUND, decision.fallback)
        assertTrue(decision.requiresForeground)
        assertTrue(decision.shouldPause)
    }

    @Test
    fun `an explicitly disabled overlay still reports the notification fallback`() {
        val decision = decideLiveSurfaceFallback(
            active.copy(floatingControlsEnabled = false, notificationAvailable = true),
            overlayWindowVisible = false
        )
        assertEquals(LiveSurfaceFallback.NOTIFICATION, decision.fallback)
    }
}
