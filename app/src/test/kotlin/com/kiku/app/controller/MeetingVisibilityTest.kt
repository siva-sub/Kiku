package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.session.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingVisibilityTest {
    private val meeting = SessionSummary("one", "Design", "design.md", 10, emptyList(), 1, false)
    private val line = Utterance("u1", "one", Stream.THEM, SpeakerLabel.Them, "Design review",
        startMs = 100, endMs = 900)
    private val original = AppSnapshot(
        sessions = listOf(meeting), recoverySessionIds = listOf("one"),
        document = SessionDocument("one", "Design", listOf(line), null, myNotes = "Unfinished draft"),
        transcript = listOf(line), queryMessage = "Old result",
        navigation = AppNavigation(1, AppDestination.SESSIONS, "one"),
        audioSeek = PendingAudioSeek(1, "one", 100, "u1"),
        voiceHints = listOf(VoiceHint("one", SpeakerLabel.Local(1), 2, 6100, "u1"))
    )

    @Test fun `archive keeps the reader draft but immediately clears retained meeting context`() {
        val archived = original.hideMeeting("one", trashed = false)
        assertEquals(original.document, archived.document)
        assertTrue(archived.sessions.isEmpty())
        assertEquals(listOf(meeting), archived.archivedMeetings)
        assertTrue(archived.recoverySessionIds.isEmpty())
        assertTrue(archived.transcript.isEmpty())
        assertTrue(archived.voiceHints.isEmpty())
        assertNull(archived.queryMessage)
        assertNull(archived.navigation)
        assertNull(archived.audioSeek)
        val trashed = archived.hideMeeting("one", trashed = true)
        assertNull(trashed.document)
        assertTrue(trashed.archivedMeetings.isEmpty())
    }

    @Test fun `hiding a different meeting leaves reader and recording state alone`() {
        val live = original.copy(liveSessionId = "one")
        assertEquals(live, live.hideMeeting("two", trashed = true))
    }
}
