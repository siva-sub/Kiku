package com.kiku.app.overlay

import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceModelHealth
import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SurfaceTextTest {
    @Test
    fun `a bubble names the prompt count without reading private content or the prompt kind`() {
        assertEquals("1 new prompt", SurfaceText.promptBadge(1))
        assertEquals("3 new prompts", SurfaceText.promptBadge(3))
        assertEquals("Prompt", SurfaceText.promptBadge(0))
    }

    @Test
    fun `elapsed time names hours and minutes`() {
        assertEquals("12:04", SurfaceText.elapsed(724_000))
        assertEquals("1:02:03", SurfaceText.elapsed(3_723_000))
    }

    @Test
    fun `negative elapsed time is never displayed`() {
        assertEquals("00:00", SurfaceText.elapsed(-1_000))
    }

    @Test
    fun `the bubble keeps a short label for large font scales`() {
        assertEquals("5s", SurfaceText.bubbleElapsed(5_000))
        assertEquals("12m", SurfaceText.bubbleElapsed(724_000))
        assertEquals("1h", SurfaceText.bubbleElapsed(3_723_000))
    }

    @Test
    fun `state words name paused and muted rather than relying on colour`() {
        val active = LiveSurfaceState(sessionId = "s", phase = SessionPhase.RECORDING)
        assertEquals("Recording", SurfaceText.stateWords(active))
        assertEquals("Paused", SurfaceText.stateWords(active.copy(paused = true)))
        assertEquals("Mic muted", SurfaceText.stateWords(active.copy(muted = true)))
        assertEquals("Stopping", SurfaceText.stateWords(active.copy(phase = SessionPhase.STOPPING)))
    }

    @Test
    fun `unchecked model health is not displayed as ready`() {
        assertNotEquals(
            SurfaceText.modelHealthLabel(SurfaceModelHealth.READY),
            SurfaceText.modelHealthLabel(SurfaceModelHealth.NOT_CHECKED)
        )
        assertEquals("Models: not checked", SurfaceText.modelHealthLabel(SurfaceModelHealth.NOT_CHECKED))
    }

    @Test
    fun `source labels name what is captured`() {
        assertEquals("Microphone", SurfaceText.sourceLabel(CaptureTier.MIC_ONLY))
        assertEquals("Mic + app audio", SurfaceText.sourceLabel(CaptureTier.PLAYBACK))
        assertEquals("Mic + call audio", SurfaceText.sourceLabel(CaptureTier.PRIVILEGED))
    }

    @Test
    fun `evidence count is always stated`() {
        assertEquals("No sources", SurfaceText.evidenceLabel(0))
        assertEquals("1 source", SurfaceText.evidenceLabel(1))
        assertEquals("3 sources", SurfaceText.evidenceLabel(3))
    }
}
