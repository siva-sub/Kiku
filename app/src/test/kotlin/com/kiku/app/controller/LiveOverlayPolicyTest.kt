package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureState
import com.kiku.core.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveOverlayPolicyTest {

    private val active = LiveSurfaceState(
        sessionId = "session-a",
        phase = SessionPhase.RECORDING,
        floatingControlsEnabled = true,
        overlayAccess = SurfaceAccess.GRANTED
    )

    @Test
    fun `the real host attaches only for a backgrounded active opted-in session with access`() {
        assertEquals(
            FloatingHostAction.ATTACH,
            floatingHostAction(active, appVisible = false, canDrawOverlays = true, keyguardLocked = false)
        )
    }

    @Test
    fun `foreground terminal revoked locked and disabled states detach the host`() {
        assertEquals(
            FloatingHostAction.DETACH,
            floatingHostAction(active, appVisible = true, canDrawOverlays = true, keyguardLocked = false)
        )
        assertEquals(
            FloatingHostAction.DETACH,
            floatingHostAction(
                active.copy(phase = SessionPhase.DONE),
                appVisible = false,
                canDrawOverlays = true,
                keyguardLocked = false
            )
        )
        assertEquals(
            FloatingHostAction.DETACH,
            floatingHostAction(
                active.copy(overlayAccess = SurfaceAccess.DENIED),
                appVisible = false,
                canDrawOverlays = true,
                keyguardLocked = false
            )
        )
        assertEquals(
            FloatingHostAction.DETACH,
            floatingHostAction(active, appVisible = false, canDrawOverlays = false, keyguardLocked = false)
        )
        assertEquals(
            FloatingHostAction.DETACH,
            floatingHostAction(active, appVisible = false, canDrawOverlays = true, keyguardLocked = true)
        )
        assertEquals(
            FloatingHostAction.DETACH,
            floatingHostAction(
                active.copy(floatingControlsEnabled = false),
                appVisible = false,
                canDrawOverlays = true,
                keyguardLocked = false
            )
        )
    }

    @Test
    fun `a background transition with notifications never pauses the microphone`() {
        val fallback = controlsFallback(
            active.copy(appVisible = false, notificationAvailable = true),
            overlayWindowVisible = false
        )

        assertFalse(fallback.pauseCapture)
        assertNull(fallback.notice)
    }

    @Test
    fun `a visible app or overlay never pauses the microphone`() {
        assertFalse(controlsFallback(active.copy(appVisible = true), overlayWindowVisible = false).pauseCapture)
        assertFalse(
            controlsFallback(active.copy(appVisible = false, notificationAvailable = false), true).pauseCapture
        )
    }

    @Test
    fun `no window and no notification asks for the existing pause path and a content-free notice`() {
        val fallback = controlsFallback(
            active.copy(appVisible = false, notificationAvailable = false),
            overlayWindowVisible = false
        )

        assertTrue(fallback.pauseCapture)
        assertEquals(controlsUnavailableNotice, fallback.notice)
        assertEquals(LiveSurfaceAction.OpenKiku, fallback.notice?.action)
        assertFalse(fallback.notice?.text?.contains("session") == true)
    }

    @Test
    fun `an already paused session is not paused again`() {
        val fallback = controlsFallback(
            active.copy(paused = true, appVisible = false, notificationAvailable = false),
            overlayWindowVisible = false
        )

        assertFalse(fallback.pauseCapture)
    }

    @Test
    fun `returning and resuming the same meeting rearms background pause without repeating a pending command`() {
        val gate = ControlsPauseGate()
        val recording = CaptureState(sessionId = active.sessionId, phase = CapturePhase.RECORDING)
        val current = AppSnapshot(liveSessionId = active.sessionId, phase = SessionPhase.RECORDING)
        val background = active.copy(appVisible = false, notificationAvailable = false)
        val foreground = background.copy(appVisible = true)

        repeat(2) {
            assertTrue(gate.next(background, false, current, recording).pauseCapture)
            assertFalse(gate.next(background.copy(elapsedMs = 500L), false, current, recording).pauseCapture)
            assertFalse(gate.next(background.copy(paused = true), false, current.copy(paused = true),
                recording.copy(phase = CapturePhase.PAUSED, paused = true)).pauseCapture)
            assertFalse(gate.next(foreground, false, current, recording).pauseCapture)
        }
    }

    @Test
    fun `an old foreground snapshot cannot toggle a paused recorder or another meeting`() {
        val gate = ControlsPauseGate()
        val recording = CaptureState(sessionId = active.sessionId, phase = CapturePhase.RECORDING)
        val current = AppSnapshot(liveSessionId = active.sessionId, phase = SessionPhase.RECORDING)
        val background = active.copy(appVisible = false, notificationAvailable = false)

        assertFalse(gate.next(background, false, current,
            recording.copy(phase = CapturePhase.PAUSED, paused = true)).pauseCapture)
        assertFalse(gate.next(background, false, current, recording.copy(sessionId = "session-b")).pauseCapture)
        assertFalse(gate.next(background, false, current.copy(liveSessionId = "session-b"), recording).pauseCapture)
        assertTrue(gate.next(background, false, current, recording).pauseCapture)
    }

    @Test
    fun `commands map to typed focusable-Kiku navigation without free text`() {
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.ASK, "session-a", "suggestion-a"),
            navigationFor(LiveSurfaceAction.OpenAsk("session-a", "suggestion-a"), "session-a")
        )
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.CITATIONS, "session-a", "suggestion-a"),
            navigationFor(LiveSurfaceAction.OpenCitations("session-a", "suggestion-a"), "session-a")
        )
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.ASK, "session-a", quickAsk = QuickAsk.DECISIONS),
            navigationFor(LiveSurfaceAction.AskQuick("session-a", QuickAsk.DECISIONS), "session-a")
        )
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.LIVE, "session-a"),
            navigationFor(LiveSurfaceAction.OpenKiku, "session-a")
        )
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.DIAGNOSTICS),
            navigationFor(LiveSurfaceAction.OpenDiagnostics, null)
        )
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.SOURCE_INFO),
            navigationFor(LiveSurfaceAction.OpenSourceInfo, null)
        )
        assertEquals(
            LiveSurfaceNavigation(KikuDestination.NOTIFICATION_SETTINGS),
            navigationFor(LiveSurfaceAction.OpenNotificationSettings, null)
        )
        assertNull(navigationFor(LiveSurfaceAction.Stop("session-a"), "session-a"))
    }

    @Test
    fun `a command is rechecked against the bridge's current session before dispatch`() {
        val snapshot = AppSnapshot(liveSessionId = "session-a", phase = SessionPhase.RECORDING)

        assertTrue(bridgeAccepts(LiveSurfaceAction.Stop("session-a"), snapshot))
        assertFalse(bridgeAccepts(LiveSurfaceAction.Stop("session-b"), snapshot))
        assertFalse(
            bridgeAccepts(
                LiveSurfaceAction.TogglePause("session-a"),
                snapshot.copy(phase = SessionPhase.DONE)
            )
        )
    }

    @Test
    fun `both floating preferences default off`() {
        assertFalse(LiveOverlayPreferences().floatingControlsEnabled)
        assertFalse(LiveOverlayPreferences().previewEnabled)
    }
}
