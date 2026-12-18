package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A saved citation is rechecked against the live projection, and a hidden/deleted source reveals no text. */
class ChatCitationResolverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixture() = ChatFixture(tmp.newFolder())

    private fun seeded(): Pair<ChatFixture, List<ChatCitation>> {
        val fixture = fixture()
        fixture.meeting(
            "m1", "Roadmap", 1_000,
            listOf(fixture.line("m1", "We launch in May.", 12_000)),
            myNotes = "Ask Ana about the rollout."
        )
        val snapshot = ChatScopeResolver(fixture.sessions).resolve(ChatScope.AllActive)
        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(snapshot)
        return fixture to corpus.passages.map { it.citation }
    }

    @Test
    fun `an unchanged transcript citation resolves with its real timestamp`() {
        val (fixture, citations) = seeded()
        val transcript = citations.filterIsInstance<ChatCitation.Transcript>().single()

        val resolution = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(transcript)

        assertEquals(ChatCitationStatus.AVAILABLE, resolution.status)
        assertEquals("We launch in May.", resolution.currentExcerpt)
        assertEquals(12_000L, resolution.currentTimestampMs)
    }

    @Test
    fun `a corrected transcript is changed and shows only the current text`() {
        val (fixture, citations) = seeded()
        val transcript = citations.filterIsInstance<ChatCitation.Transcript>().single()
        assertTrue(MeetingEditor(fixture.sessions).editTranscript("m1", transcript.utteranceId, "We launch in June."))

        val resolution = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(transcript)

        assertEquals(ChatCitationStatus.CHANGED, resolution.status)
        assertEquals("We launch in June.", resolution.currentExcerpt)
    }

    @Test
    fun `a hidden transcript is hidden and exposes no old text`() {
        val (fixture, citations) = seeded()
        val transcript = citations.filterIsInstance<ChatCitation.Transcript>().single()
        assertTrue(MeetingEditor(fixture.sessions).hideUtterance("m1", transcript.utteranceId))

        val resolution = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(transcript)

        assertEquals(ChatCitationStatus.HIDDEN, resolution.status)
        assertNull(resolution.currentExcerpt)
    }

    @Test
    fun `an unknown transcript reference is unavailable without looking up its file`() {
        val (fixture, citations) = seeded()
        val source = citations.filterIsInstance<ChatCitation.Transcript>().single()
        val missing = source.copy(meetingId = "invalid id")

        val results = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(listOf(missing, source))

        assertEquals(listOf(ChatCitationStatus.UNAVAILABLE, ChatCitationStatus.AVAILABLE), results.map { it.status })
        assertNull(results.first().currentExcerpt)
    }

    @Test
    fun `a deleted meeting is unavailable and exposes no old text`() {
        val (fixture, citations) = seeded()
        val transcript = citations.filterIsInstance<ChatCitation.Transcript>().single()
        assertTrue(fixture.sessions.delete("m1"))

        val resolution = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(transcript)

        assertEquals(ChatCitationStatus.UNAVAILABLE, resolution.status)
        assertNull(resolution.currentExcerpt)
    }

    @Test
    fun `a trashed meeting is unavailable`() {
        val (fixture, citations) = seeded()
        val note = citations.filterIsInstance<ChatCitation.ReaderNote>().single()
        assertTrue(SessionTrash(fixture.sessions).move("m1"))

        val resolution = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(note)

        assertEquals(ChatCitationStatus.UNAVAILABLE, resolution.status)
        assertNull(resolution.currentExcerpt)
    }

    @Test
    fun `a reader note has no timestamp and changes when the notes change`() {
        val (fixture, citations) = seeded()
        val note = citations.filterIsInstance<ChatCitation.ReaderNote>().single()
        val before = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(note)
        assertEquals(ChatCitationStatus.AVAILABLE, before.status)
        assertNull(before.currentTimestampMs)

        fixture.notes.saveMyNotes("m1", "A different note.")
        val after = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(note)

        assertEquals(ChatCitationStatus.CHANGED, after.status)
        assertNull(after.currentTimestampMs)
    }

    @Test
    fun `a blank notes section makes the note citation unavailable`() {
        val (fixture, citations) = seeded()
        val note = citations.filterIsInstance<ChatCitation.ReaderNote>().single()
        fixture.notes.saveMyNotes("m1", "")

        val resolution = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(note)

        assertEquals(ChatCitationStatus.UNAVAILABLE, resolution.status)
        assertNull(resolution.currentExcerpt)
    }
}
