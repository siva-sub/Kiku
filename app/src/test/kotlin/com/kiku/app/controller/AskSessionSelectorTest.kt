package com.kiku.app.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskSessionSelectorTest {
    @Test fun bubbleUsesOnlyTheRecordingAndNeverAStaleDocumentOrImportedAudio() {
        val older = SessionDocument("older", "Old", emptyList(), null)
        val live = AppSnapshot(liveSessionId = "live", document = older,
            phase = com.kiku.core.SessionPhase.RECORDING)
        assertNull(AskSessionSelector.fromLiveSurface(live.copy(speechQueued = true)))
        listOf(com.kiku.core.SessionPhase.STOPPING, com.kiku.core.SessionPhase.SAVING,
            com.kiku.core.SessionPhase.DONE).forEach {
            assertNull(AskSessionSelector.fromLiveSurface(live.copy(phase = it)))
        }
        assertEquals(AskTarget("live", true), AskSessionSelector.fromLiveSurface(live))
        assertNull(AskSessionSelector.fromLiveSurface(live.copy(importingAudio = true)))
        assertNull(AskSessionSelector.fromLiveSurface(live.copy(liveSessionId = null)))
    }

    @Test
    fun `the visible document wins while it is the recording`() {
        assertEquals(AskTarget("meeting-a", isLive = true), AskSessionSelector.select("meeting-a", "meeting-a"))
    }

    @Test
    fun `an older visible document is not the live session`() {
        val target = AskSessionSelector.select("meeting-a", "meeting-b")
        assertEquals("meeting-a", target?.sessionId)
        assertFalse(target?.isLive ?: true)
    }

    @Test
    fun `without a visible document the active recording is the target`() {
        assertEquals(AskTarget("meeting-b", isLive = true), AskSessionSelector.select(null, "meeting-b"))
    }

    @Test
    fun `no document and no recording has no target`() {
        assertNull(AskSessionSelector.select(null, null))
    }

    @Test
    fun `a document opened after the recording ended is a past-meeting target`() {
        val target = AskSessionSelector.select("meeting-a", null)
        assertTrue(target != null && !target.isLive)
    }
}
