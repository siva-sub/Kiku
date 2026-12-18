package com.kiku.app.controller

import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase
import com.kiku.core.SuggestionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveSurfaceReducerTest {
    private val started = LiveSurfaceReducer.reduce(
        LiveSurfaceState(),
        LiveSurfaceEvent.CaptureStarted("session-a", CaptureTier.PLAYBACK)
    )

    @Test
    fun `starting a session replaces the previous session's private content`() {
        val dirty = started.copy(
            elapsedMs = 12_000,
            previewEnabled = true,
            suggestion = SurfaceSuggestion("old", SuggestionKind.SURFACE, 4, "old text"),
            notice = SurfaceNotice(SurfaceNoticeKind.INFO, "old notice"),
            transcriptLines = listOf(SurfaceTranscriptLine("old", "You", "old line", false)),
            modelHealth = SurfaceModelHealth.READY
        )
        val clean = LiveSurfaceReducer.reduce(
            dirty,
            LiveSurfaceEvent.CaptureStarted("session-b", CaptureTier.MIC_ONLY)
        )
        assertEquals("session-b", clean.sessionId)
        assertEquals(SessionPhase.RECORDING, clean.phase)
        assertEquals(CaptureTier.MIC_ONLY, clean.captureTier)
        assertEquals(SurfaceModelHealth.NOT_CHECKED, clean.modelHealth)
        assertNull(clean.suggestion)
        assertNull(clean.notice)
        assertEquals(emptyList<SurfaceTranscriptLine>(), clean.transcriptLines)
    }

    @Test
    fun `a tick from a previous session cannot move the current surface`() {
        val state = LiveSurfaceReducer.reduce(
            started,
            LiveSurfaceEvent.CaptureTick("stale", SessionPhase.RECORDING, 99_000, true, true, 1f, 1f)
        )
        assertEquals(started, state)
    }

    @Test
    fun `meter values are clamped and elapsed time is never negative`() {
        val state = LiveSurfaceReducer.reduce(
            started,
            LiveSurfaceEvent.CaptureTick("session-a", SessionPhase.RECORDING, -4, false, false, 1.8f, -0.2f)
        )
        assertEquals(0L, state.elapsedMs)
        assertEquals(1f, state.micLevel, 0f)
        assertEquals(0f, state.systemLevel, 0f)
    }

    @Test
    fun `a terminal tick clears the transcript and session binding`() {
        val state = LiveSurfaceReducer.reduce(
            started.copy(transcriptLines = listOf(SurfaceTranscriptLine("u1", "You", "hello", false))),
            LiveSurfaceEvent.CaptureTick("session-a", SessionPhase.FAILED, 900, false, false, 0.2f, 0.2f)
        )
        assertNull(state.sessionId)
        assertEquals(SessionPhase.FAILED, state.phase)
        assertEquals(emptyList<SurfaceTranscriptLine>(), state.transcriptLines)
    }

    @Test
    fun `the transcript is bounded to the last three distinct lines with one provisional`() {
        val state = LiveSurfaceReducer.reduce(
            started.copy(previewEnabled = true),
            LiveSurfaceEvent.TranscriptUpdated(
                listOf(
                    SurfaceTranscriptLine("u1", "You", "one", false),
                    SurfaceTranscriptLine("u2", "You", "two", false),
                    SurfaceTranscriptLine("u2", "You", "two repeated", false),
                    SurfaceTranscriptLine("u3", "Them", "three", false),
                    SurfaceTranscriptLine("u4", "Them", "four provisional", true),
                    SurfaceTranscriptLine("u5", "Them", "five provisional", true)
                )
            )
        )
        assertEquals(listOf("u2", "u3", "u5"), state.transcriptLines.map { it.id })
        assertEquals("two repeated", state.transcriptLines.first { it.id == "u2" }.text)
        assertEquals(1, state.transcriptLines.count { it.provisional })
        assertEquals("five provisional", state.transcriptLines.last().text)
    }

    @Test
    fun `a suggestion never carries preview text while the preference is off`() {
        val state = LiveSurfaceReducer.reduce(
            started,
            LiveSurfaceEvent.SuggestionChanged(
                SurfaceSuggestion("s1", SuggestionKind.PUSHBACK, 2, "should not reach the window")
            )
        )
        assertNull(state.suggestion?.previewLine)
        assertEquals(2, state.suggestion?.evidenceCount)
    }

    @Test
    fun `turning preview off strips text that is already in the state`() {
        val enabled = LiveSurfaceReducer.reduce(
            started.copy(previewEnabled = true),
            LiveSurfaceEvent.SuggestionChanged(
                SurfaceSuggestion("s1", SuggestionKind.RECALL, 1, "visible while enabled")
            )
        )
        assertEquals("visible while enabled", enabled.suggestion?.previewLine)
        val disabled = LiveSurfaceReducer.reduce(
            enabled,
            LiveSurfaceEvent.PreferencesChanged(floatingControlsEnabled = true, previewEnabled = false)
        )
        assertNull(disabled.suggestion?.previewLine)
    }

    @Test
    fun `turning preview off removes previous text and ignores new transcript ticks`() {
        val lines = LiveSurfaceEvent.TranscriptUpdated(listOf(SurfaceTranscriptLine("u1", "You", "hello", false)))
        val enabled = LiveSurfaceReducer.reduce(started.copy(previewEnabled = true), lines)
        val disabled = LiveSurfaceReducer.reduce(enabled, LiveSurfaceEvent.PreferencesChanged(true, false))
        assertEquals(emptyList<SurfaceTranscriptLine>(), disabled.transcriptLines)
        assertEquals(emptyList<SurfaceTranscriptLine>(), LiveSurfaceReducer.reduce(disabled, lines).transcriptLines)
    }

    @Test
    fun `model health and special access begin unchecked and only change from injected events`() {
        assertEquals(SurfaceModelHealth.NOT_CHECKED, started.modelHealth)
        assertEquals(SurfaceAccess.NOT_CHECKED, started.overlayAccess)
        assertEquals(false, started.notificationAvailable)
        val changed = LiveSurfaceReducer.reduce(
            started,
            LiveSurfaceEvent.ModelHealthChanged(SurfaceModelHealth.READY)
        )
        val accessed = LiveSurfaceReducer.reduce(
            changed,
            LiveSurfaceEvent.AccessChanged(SurfaceAccess.GRANTED, notificationAvailable = true)
        )
        assertEquals(SurfaceModelHealth.READY, accessed.modelHealth)
        assertEquals(SurfaceAccess.GRANTED, accessed.overlayAccess)
        assertEquals(true, accessed.notificationAvailable)
    }

    @Test
    fun `ending a session clears every live field but keeps the reader's preferences`() {
        val ended = LiveSurfaceReducer.reduce(
            started.copy(previewEnabled = true, floatingControlsEnabled = true),
            LiveSurfaceEvent.CaptureEnded
        )
        assertNull(ended.sessionId)
        assertEquals(SessionPhase.IDLE, ended.phase)
        assertEquals(true, ended.previewEnabled)
        assertEquals(true, ended.floatingControlsEnabled)
        assertEquals(emptyList<SurfaceTranscriptLine>(), ended.transcriptLines)
    }
}
