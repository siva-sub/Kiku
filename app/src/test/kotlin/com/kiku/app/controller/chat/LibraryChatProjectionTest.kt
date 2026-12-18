package com.kiku.app.controller.chat

import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationResolution
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryChatProjectionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `hidden and changed citations never expose removed source text`() {
        val hidden = citation("t:m1:hidden", "the secret price is 999")
        val changed = citation("t:m1:changed", "old wording")
        val available = citation("t:m1:available", "We launch in May.")
        val conversation = ChatConversation(
            id = "conv", title = "Roadmap", scope = ChatScope.AllActive, scopeRevision = "rev",
            createdAtMs = 1, updatedAtMs = 1,
            messages = listOf(ChatMessage(
                id = "answer", conversationId = "conv", role = ChatRole.ASSISTANT, text = "Cited answer",
                status = ChatMessageStatus.ANSWERED, createdAtMs = 1,
                citations = listOf(hidden, changed, available)
            ))
        )
        val resolutions = listOf(
            ChatCitationResolution(hidden, ChatCitationStatus.HIDDEN),
            ChatCitationResolution(changed, ChatCitationStatus.CHANGED,
                currentExcerpt = "visible but changed"),
            ChatCitationResolution(available, ChatCitationStatus.AVAILABLE,
                currentExcerpt = "We launch in May.\nConfirmed.")
        )

        val projected = LibraryChatProjection.withSanitizedCitations(conversation) { resolutions }
        val previews = projected.messages.single().citations.map { it.excerpt }

        assertEquals(listOf("Source is hidden", "Source changed since this answer",
            "We launch in May. Confirmed."), previews)
        assertFalse(previews.joinToString(" ").contains("secret price"))
    }

    @Test
    fun `unavailable citations conceal meeting and speaker details without rewriting saved history`() {
        val source = citation("t:m1:missing", "May delivery")
        val answer = ChatMessage("answer", "conv", ChatRole.ASSISTANT, "Prior answer", ChatMessageStatus.ANSWERED,
            1, citations = listOf(source))
        val conversation = ChatConversation("conv", "Chat", ChatScope.AllActive, "rev", createdAtMs = 1,
            updatedAtMs = 1, messages = listOf(answer))

        val projected = LibraryChatProjection.withSanitizedCitations(conversation) {
            listOf(ChatCitationResolution(source, ChatCitationStatus.UNAVAILABLE))
        }.messages.single()

        val masked = projected.citations.single() as ChatCitation.Transcript
        assertEquals(answer.text, projected.text)
        assertNotEquals(source.excerpt, masked.excerpt)
        assertNotEquals(source.meetingTitle, masked.meetingTitle)
        assertNotEquals(source.speaker, masked.speaker)
    }

    @Test
    fun `meeting chooser excludes unfinished recovery drafts and archived sources`() {
        val sessions = SessionStore(tmp.newFolder("sessions"))
        seed(sessions)
        sessions.writeMeeting(SessionMeta("draft", 2_000, phase = SessionPhase.TRANSCRIBING),
            "Draft", null, emptyList())
        assertEquals(listOf("m1"), LibraryChatProjection.meetings(sessions).map { it.id })
        assertTrue(sessions.archive("m1"))
        assertTrue(LibraryChatProjection.meetings(sessions).isEmpty())
    }

    @Test
    fun `a meeting choice reports audio only for a real playable file and excludes trash`() {
        val sessions = SessionStore(tmp.newFolder("sessions"))
        seed(sessions)
        assertEquals(false, LibraryChatProjection.meetings(sessions).single().hasAudio)

        val audio = sessions.audioDirectory("m1")
        assertTrue(audio.mkdirs())
        File(audio, "capture.m4a").writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(true, LibraryChatProjection.meetings(sessions).single().hasAudio)

        assertTrue(SessionTrash(sessions).move("m1"))
        assertTrue(LibraryChatProjection.meetings(sessions).isEmpty())
    }

    @Test
    fun `the virtual egress key changes with the conversation scope revision or epoch`() {
        val base = LibraryChatEgressKey.of("conv", "rev-1", 0)

        assertNotEquals(base, LibraryChatEgressKey.of("conv", "rev-2", 0))
        assertNotEquals(base, LibraryChatEgressKey.of("conv", "rev-1", 1))
        assertNotEquals(base, LibraryChatEgressKey.of("other", "rev-1", 0))
        assertEquals(base, LibraryChatEgressKey.of("conv", "rev-1", 0))
    }

    private fun seed(sessions: SessionStore) {
        val utterance = Utterance(
            id = "m1-u1", sessionId = "m1", stream = Stream.ME, speaker = SpeakerLabel.You,
            text = "We launch in May.", cleanupStatus = CleanupStatus.COMPLETED, startMs = 1_000, endMs = 2_000
        )
        sessions.writeMeeting(SessionMeta("m1", 1_000, 5_000, phase = SessionPhase.DONE),
            "Roadmap", null, listOf(utterance))
    }

    private fun citation(id: String, text: String) = ChatCitation.Transcript(
        citationId = id, meetingId = "m1", meetingTitle = "Roadmap", excerpt = text,
        sourceHash = "hash-$id", utteranceId = "u-$id", timestampMs = 1_000, speaker = "You"
    )
}
