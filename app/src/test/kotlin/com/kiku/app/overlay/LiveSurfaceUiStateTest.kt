package com.kiku.app.overlay

import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceSuggestion
import com.kiku.core.SessionPhase
import com.kiku.core.SuggestionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveSurfaceUiStateTest {
    @Test
    fun `opening a prompt without a preview opens the full card in Kiku and never asks a question`() {
        val prompt = SurfaceSuggestion("card", SuggestionKind.PUSHBACK, evidenceCount = 2)
        val recording = LiveSurfaceState(sessionId = "s", phase = SessionPhase.RECORDING, suggestion = prompt)
        assertEquals(LiveSurfaceAction.OpenCitations("s", "card"), recording.promptAction())
        assertEquals(LiveSurfaceAction.OpenCitations("s", "card"), recording.copy(previewEnabled = true).promptAction())
        val preview = recording.copy(previewEnabled = true, suggestion = prompt.copy(previewLine = "first line"))
        assertEquals(LiveSurfaceAction.ReadPrompt("s", "card"), preview.promptAction())
        val earlierUnread = preview.copy(suggestion = prompt.copy(previewLine = "seen", latestSeen = true))
        assertEquals(LiveSurfaceAction.OpenCitations("s", "card"), earlierUnread.promptAction())
        val caughtUp = preview.copy(suggestion = prompt.copy(previewLine = "seen", latestSeen = true, unreadCount = 0))
        assertEquals(LiveSurfaceAction.ReadPrompt("s", "card"), caughtUp.promptAction())
        assertNull(preview.copy(aiEnabled = false).promptAction())
        assertNull(preview.copy(phase = SessionPhase.STOPPING).promptAction())
        assertNull(preview.copy(suggestion = null).promptAction())
    }

    @Test
    fun `tapping the bubble opens compact controls`() {
        val state = LiveSurfaceUiReducer.reduce(
            LiveSurfaceUiState.forSession("session-a"),
            LiveSurfaceUiEvent.TapBubble
        )
        assertEquals(SurfacePanel.CONTROLS, state.panel)
    }

    @Test
    fun `dismiss always collapses to the bubble`() {
        val expanded = LiveSurfaceUiState(sessionId = "session-a", panel = SurfacePanel.EXPANDED)
        assertEquals(SurfacePanel.BUBBLE, LiveSurfaceUiReducer.reduce(expanded, LiveSurfaceUiEvent.Collapse).panel)
    }

    @Test
    fun `a suggestion tap expands but nothing auto-expands`() {
        val controls = LiveSurfaceUiState(sessionId = "session-a", panel = SurfacePanel.CONTROLS)
        assertEquals(
            SurfacePanel.CONTROLS,
            LiveSurfaceUiReducer.reduce(controls, LiveSurfaceUiEvent.ShowControls).panel
        )
        assertEquals(SurfacePanel.EXPANDED, LiveSurfaceUiReducer.reduce(controls, LiveSurfaceUiEvent.Expand).panel)
    }

    @Test
    fun `a new session starts collapsed even when the previous panel was expanded`() {
        val expanded = LiveSurfaceUiState(sessionId = "session-a", panel = SurfacePanel.EXPANDED)
        val next = LiveSurfaceUiReducer.reduce(expanded, LiveSurfaceUiEvent.SessionChanged("session-b"))
        assertEquals("session-b", next.sessionId)
        assertEquals(SurfacePanel.BUBBLE, next.panel)
    }

    @Test
    fun `the same session keeps the reader's panel choice`() {
        val expanded = LiveSurfaceUiState(sessionId = "session-a", panel = SurfacePanel.EXPANDED)
        assertEquals(expanded, LiveSurfaceUiReducer.reduce(expanded, LiveSurfaceUiEvent.SessionChanged("session-a")))
    }
}
