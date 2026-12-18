package com.kiku.app.controller

import com.kiku.core.SessionPhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSurfaceActionTest {
    private val active = LiveSurfaceState(sessionId = "session-a", phase = SessionPhase.RECORDING)
    private val stopped = active.copy(phase = SessionPhase.STOPPING)
    private val next = active.copy(sessionId = "session-b")

    @Test
    fun `a stale stop or pause action is refused after the session changes`() {
        val stop = LiveSurfaceAction.Stop("session-a")
        assertFalse(stop.accepts(next))
        assertFalse(LiveSurfaceAction.TogglePause("session-a").accepts(next))
        assertFalse(LiveSurfaceAction.ToggleMute("session-a").accepts(next))
    }

    @Test
    fun `pause and stop are refused once capture is stopping`() {
        assertFalse(LiveSurfaceAction.Stop("session-a").accepts(stopped))
        assertFalse(LiveSurfaceAction.TogglePause("session-a").accepts(stopped))
        assertFalse(LiveSurfaceAction.ToggleMute("session-a").accepts(stopped))
    }

    @Test
    fun `a stop for the current active session is accepted`() {
        assertTrue(LiveSurfaceAction.Stop("session-a").accepts(active))
    }

    @Test
    fun `opening Ask or citations for the same stopped session remains harmless`() {
        assertTrue(LiveSurfaceAction.OpenAsk("session-a").accepts(stopped))
        assertTrue(LiveSurfaceAction.OpenCitations("session-a", "suggestion").accepts(stopped))
        assertFalse(LiveSurfaceAction.OpenAsk("session-b").accepts(stopped))
        assertTrue(LiveSurfaceAction.AskQuick("session-a", QuickAsk.RISKS).accepts(stopped))
        assertFalse(LiveSurfaceAction.AskQuick("session-b", QuickAsk.RISKS).accepts(stopped))
    }

    @Test
    fun `foreground-only actions are never session-bound`() {
        assertTrue(LiveSurfaceAction.OpenKiku.accepts(next))
        assertTrue(LiveSurfaceAction.OpenDiagnostics.accepts(next))
        assertTrue(LiveSurfaceAction.OpenSourceInfo.accepts(next))
        assertTrue(LiveSurfaceAction.OpenNotificationSettings.accepts(next))
    }
}
