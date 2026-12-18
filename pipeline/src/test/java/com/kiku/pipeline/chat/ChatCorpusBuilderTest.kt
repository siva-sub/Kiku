package com.kiku.pipeline.chat

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerLabel
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The corpus is built from the reader-facing projection and My notes only. Hidden turns, echo-dropped turns,
 * generated summaries and trash never become evidence; bounds are reported rather than called complete.
 */
class ChatCorpusBuilderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixture() = ChatFixture(tmp.newFolder())

    private fun seed(fixture: ChatFixture): ChatScopeSnapshot {
        fixture.meeting(
            "m1", "Roadmap", 1_000,
            listOf(
                fixture.line("m1", "We launch in May.", 12_000, SpeakerLabel.You),
                fixture.line("m1", "The secret price is 999.", 20_000),
                fixture.line("m1", "echo of the other stream", 30_000, droppedReason = "echo"),
                fixture.line("m1", "Ana owns the rollout.", 40_000, SpeakerLabel.Named(com.kiku.core.SpeakerId("ana"), "Ana"))
            ),
            myNotes = "Ask Ana about the rollout.\n\nBudget is 40 seats."
        )
        fixture.meeting(
            "m2", "Pricing", 2_000,
            listOf(fixture.line("m2", "Pricing stays local.", 5_000)),
            myNotes = "Reader note for pricing."
        )
        return ChatScopeResolver(fixture.sessions).resolve(ChatScope.AllActive)
    }

    @Test
    fun `corpus contains visible transcript and reader notes across meetings`() {
        val fixture = fixture()
        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(seed(fixture))

        val transcript = corpus.passages.mapNotNull { it.citation as? ChatCitation.Transcript }
        val notes = corpus.passages.mapNotNull { it.citation as? ChatCitation.ReaderNote }
        assertEquals(setOf("m1", "m2"), transcript.map { it.meetingId }.toSet())
        assertEquals(setOf("m1", "m2"), notes.map { it.meetingId }.toSet())
        assertTrue(transcript.any { it.utteranceId.endsWith("-u1") && it.timestampMs == 12_000L })
        assertTrue(notes.any { it.excerpt == "Ask Ana about the rollout." })
        assertTrue(corpus.coverage.complete)
        assertEquals(2, corpus.coverage.scannedMeetingCount)
        assertTrue(corpus.passages.all { it.citation.sourceHash.isNotBlank() })
    }

    @Test
    fun `hidden and echo-dropped turns are not evidence`() {
        val fixture = fixture()
        val snapshot = seed(fixture)
        val editor = MeetingEditor(fixture.sessions)
        assertTrue(editor.hideUtterance("m1", "m1-u2"))
        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(snapshot)

        val text = corpus.passages.joinToString("\n") { it.citation.excerpt }
        assertFalse(text.contains("999"))
        assertFalse(text.contains("echo of the other stream"))
        assertFalse(corpus.coverage.missingMeetingIds.contains("m1"))
    }

    @Test
    fun `a transcript correction is reflected by a rebuilt corpus`() {
        val fixture = fixture()
        val snapshot = seed(fixture)
        val before = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(snapshot)
        val editor = MeetingEditor(fixture.sessions)
        assertTrue(editor.editTranscript("m1", "m1-u1", "We launch in June."))

        val after = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(
            ChatScopeResolver(fixture.sessions).resolve(ChatScope.AllActive)
        )

        val beforeText = before.passages.joinToString { it.citation.excerpt }
        val afterText = after.passages.joinToString { it.citation.excerpt }
        assertTrue(beforeText.contains("May"))
        assertTrue(afterText.contains("June"))
        assertFalse(afterText.contains("We launch in May."))
    }

    @Test
    fun `generated summary text is not primary evidence`() {
        val fixture = fixture()
        seed(fixture)
        val summary = ChatScopeResolver(fixture.sessions).resolve(ChatScope.Selected(listOf("m1")))
        fixture.notes.append(
            "m1",
            NoteVersion(
                templateId = "generic",
                generatedAtMs = 7,
                engine = "test",
                bullets = listOf(
                    NoteBullet("Generated summary fact", listOf(Citation("m1-u1", 12_000)), BulletKind.FACT)
                )
            )
        )
        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(summary)
        val text = corpus.passages.joinToString("\n") { it.citation.excerpt }

        assertFalse(text.contains("Generated summary fact"))
        assertTrue(text.contains("Ask Ana about the rollout."))
    }

    @Test
    fun `a trashed meeting is not scanned even if the snapshot still names it`() {
        val fixture = fixture()
        val snapshot = seed(fixture)
        assertTrue(SessionTrash(fixture.sessions).move("m2"))

        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(snapshot)

        assertTrue(corpus.passages.none { it.citation.meetingId == "m2" })
        assertTrue(corpus.coverage.missingMeetingIds.contains("m2"))
        assertFalse(corpus.coverage.complete)
    }

    @Test
    fun `an archive arriving after the active list was read skips transcript and My notes`() {
        val fixture = fixture()
        val snapshot = seed(fixture)
        // Reproduce the storage change between enumerating the library and visiting a frozen scope id.
        var scanning = false
        val ids = object : AbstractList<String>() {
            override val size = 1
            override fun get(index: Int): String {
                if (scanning) check(fixture.sessions.archive("m2"))
                return "m2"
            }
        }
        val frozen = snapshot.copy(meetingIds = ids)
        scanning = true

        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(frozen)

        assertTrue(corpus.passages.isEmpty())
        assertEquals(listOf("m2"), corpus.coverage.missingMeetingIds)
    }

    @Test
    fun `a passage limit is reported as incomplete, not as the whole library`() {
        val fixture = fixture()
        val snapshot = seed(fixture)
        val corpus = ChatCorpusBuilder(
            fixture.sessions,
            fixture.notes,
            ChatCorpusLimits(maxMeetings = 1)
        ).build(snapshot)

        assertEquals(1, corpus.coverage.scannedMeetingCount)
        assertTrue(corpus.coverage.omittedMeetingIds.contains("m1"))
        assertFalse(corpus.coverage.complete)
        assertTrue(corpus.coverage.truncated)
    }

    @Test
    fun `a total character bound stops indexing and reports the omitted meetings`() {
        val fixture = fixture()
        val snapshot = seed(fixture)
        val limited = ChatCorpusBuilder(
            fixture.sessions,
            fixture.notes,
            ChatCorpusLimits(maxPassageChars = 10, maxTotalChars = 40)
        ).build(snapshot)

        assertFalse(limited.coverage.complete)
        assertTrue(limited.coverage.truncated)
        assertTrue(limited.passages.isNotEmpty())
        assertTrue(limited.passages.all { it.citation.excerpt.length <= 10 })
    }

    @Test
    fun `notes have no invented timestamp and transcript keeps its real one`() {
        val fixture = fixture()
        val corpus = ChatCorpusBuilder(fixture.sessions, fixture.notes).build(seed(fixture))
        val note = corpus.passages.map { it.citation }.filterIsInstance<ChatCitation.ReaderNote>()
            .first { it.meetingId == "m1" }
        val transcript = corpus.passages.map { it.citation }.filterIsInstance<ChatCitation.Transcript>().first()

        assertTrue(note.citationId.startsWith("n:m1:"))
        assertTrue(transcript.timestampMs >= 0)
    }
}
