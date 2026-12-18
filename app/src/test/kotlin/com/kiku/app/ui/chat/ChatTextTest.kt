package com.kiku.app.ui.chat

import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTextTest {

    @Test
    fun `scope text names all meetings or the selected count`() {
        assertEquals("All active meetings", chatScopeLabel(ChatScope.AllActive))
        assertEquals(
            "Selected meetings · 2",
            chatScopeLabel(ChatScope.Selected(listOf("m1", "m2")))
        )
    }

    @Test
    fun `transcript evidence carries the real timestamp and speaker`() {
        val citation = transcriptCitation(
            citationId = "c1",
            meetingId = "m1",
            timestampMs = 90_000
        )
        assertEquals("Transcript evidence", chatCitationSourceLabel(citation))
        assertEquals("1:30 · Ana", chatCitationLocation(citation))
    }

    @Test
    fun `reader-note evidence never invents an audio timestamp`() {
        val citation = readerNoteCitation()
        assertEquals("Reader note", chatCitationSourceLabel(citation))
        assertEquals("no audio timestamp", chatCitationLocation(citation))
    }

    @Test
    fun `seek is offered only when the cited meeting kept audio`() {
        val citation = transcriptCitation()
        assertTrue(chatCitationCanSeek(citation, listOf(ChatMeetingChoice("m1", "Standup", hasAudio = true))))
        assertFalse(chatCitationCanSeek(citation, listOf(ChatMeetingChoice("m1", "Standup", hasAudio = false))))
        assertFalse(
            chatCitationCanSeek(
                readerNoteCitation(),
                listOf(ChatMeetingChoice("m1", "Standup", hasAudio = true))
            )
        )
    }

    @Test
    fun `selected meetings preserve controller order and exclude the rest`() {
        val meetings = listOf(
            ChatMeetingChoice("m1", "Standup"),
            ChatMeetingChoice("m2", "Retro"),
            ChatMeetingChoice("m3", "Planning")
        )
        assertEquals(
            listOf("m1", "m3"),
            selectedMeetings(ChatScope.Selected(listOf("m3", "m1")), meetings).map { it.id }
        )
        assertEquals(
            meetings,
            selectedMeetings(ChatScope.AllActive, meetings)
        )
    }

    @Test
    fun `status text never quotes content and names the failed stage`() {
        assertEquals(
            "Searching the selected meetings and writing an answer\u2026",
            chatStatusLabel(ChatMessageStatus.PENDING, null)
        )
        assertNull(chatStatusLabel(ChatMessageStatus.ANSWERED, null))
        assertEquals(
            "A cited source changed while checking the citations.",
            chatStatusLabel(
                ChatMessageStatus.FAILED,
                ChatFailure(ChatFailureReason.CITED_SOURCE_CHANGED, ChatFailureStage.VALIDATION)
            )
        )
    }

    @Test
    fun `retry is offered only for a saved unfinished answer`() {
        assertTrue(chatMessageCanRetry(ChatMessageStatus.CANCELLED))
        assertTrue(chatMessageCanRetry(ChatMessageStatus.INTERRUPTED))
        assertFalse(chatMessageCanRetry(ChatMessageStatus.PENDING))
        assertFalse(chatMessageCanRetry(ChatMessageStatus.ANSWERED))
        assertFalse(chatMessageCanRetry(ChatMessageStatus.ASKED))
    }

    private fun transcriptCitation(
        citationId: String = "c1",
        meetingId: String = "m1",
        timestampMs: Long = 90_000
    ): ChatCitation.Transcript = ChatCitation.Transcript(
        citationId = citationId,
        meetingId = meetingId,
        meetingTitle = "Standup",
        excerpt = "We decided to ship on Friday.",
        sourceHash = "sha256:abc",
        utteranceId = "u1",
        timestampMs = timestampMs,
        speaker = "Ana"
    )

    private fun readerNoteCitation(): ChatCitation.ReaderNote = ChatCitation.ReaderNote(
        citationId = "c2",
        meetingId = "m1",
        meetingTitle = "Standup",
        excerpt = "My note to check the deck.",
        sourceHash = "sha256:def"
    )
}
