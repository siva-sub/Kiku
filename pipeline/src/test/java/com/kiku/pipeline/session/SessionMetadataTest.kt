package com.kiku.pipeline.session

import com.kiku.core.DerivedTitle
import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TitleSource
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionMetadataTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val meta = SessionMeta("s1", 1000, title = DerivedTitle("Budget", TitleSource.TOPIC))
    private val turn = Utterance("u1", meta.id, Stream.ME, SpeakerLabel.You, "Budget", startMs = 1, endMs = 1000)

    @Test fun `manual title and tags travel with the meeting across restart and stale automatic rewrites`() {
        val original = store.writeMeeting(meta, "Budget", MeetingNotes("Summary text"), listOf(turn))
        val tags = listOf("Road map", "旅行预算", "A, B", "Quoted \"tag\"", "C#")
        assertEquals(listOf("Budget"), store.list().single().tags)
        NotesStore(store).saveMyNotes(meta.id, "My note")
        val before = MeetingFile.parse(original.readText())
        val renamed = requireNotNull(store.updateMetadata(meta.id, "  Project  plan ", tags + "#road map"))
        assertFalse(original.exists())
        assertTrue(renamed.name.endsWith("-project-plan.md"))
        val parsed = MeetingFile.parse(renamed.readText())
        assertEquals(before.sections, parsed.sections)
        assertEquals("Project plan", parsed.title)
        assertEquals(parsed.title, parsed.frontmatter["title"])
        assertEquals(tags, parsed.displayTags())

        val reopened = SessionStore(tmp.root)
        reopened.writeMeeting(meta, "Hiring", null, listOf(turn.copy(text = "Hiring")))
        assertEquals(DerivedTitle("Project plan", TitleSource.USER), reopened.metadata(meta.id)?.title)
        assertEquals(tags, reopened.list().single().tags)
        assertEquals("My note", NotesStore(reopened).read(meta.id).myNotes)
        reopened.rename(meta.id, "Revised title")
        assertEquals(tags, reopened.list().single().tags)
    }

    @Test fun `clearing tags stays empty through transcript corrections and trash restore`() {
        store.writeMeeting(meta, "Budget", null, listOf(turn))
        assertTrue(store.append(SessionEvent.Heard(turn)))
        store.updateMetadata(meta.id, "Expenses", emptyList())
        assertTrue(MeetingEditor(store).editTranscript(meta.id, turn.id, "Flight booking. Flight booking."))
        val trash = SessionTrash(store)
        assertTrue(trash.move(meta.id))
        assertNull(store.updateMetadata(meta.id, "Stale", listOf("Ignore")))
        assertTrue(trash.restore(meta.id))
        val summary = SessionStore(tmp.root).list().single()
        assertEquals("Expenses", summary.title)
        assertTrue(summary.tags.isEmpty())
    }

    @Test fun `a delayed generated rename cannot displace pinned or archived metadata`() {
        store.writeMeeting(meta, "Budget", null, listOf(turn))
        assertTrue(store.archive(meta.id))
        store.rename(meta.id, "Late", TitleSource.TOPIC)
        assertEquals("Budget", store.archived().single().title)
        store.updateMetadata(meta.id, "Archived edit", listOf("Review"))
        assertEquals(listOf("Review"), store.archived().single().tags)
        assertTrue(store.unarchive(meta.id))
        store.rename(meta.id, "Late", TitleSource.TOPIC)
        assertEquals(DerivedTitle("Archived edit", TitleSource.USER), store.metadata(meta.id)?.title)
    }

    @Test fun `an unfinished meeting allows reader edits but not generated renames`() {
        store.writeMeeting(meta.copy(phase = SessionPhase.FAILED), "Budget", null, listOf(turn))
        store.rename(meta.id, "Late", TitleSource.TOPIC)
        assertEquals("Budget", store.metadata(meta.id)?.title?.text)
        store.updateMetadata(meta.id, "Recover this", listOf("Draft"))
        assertEquals(DerivedTitle("Recover this", TitleSource.USER), store.metadata(meta.id)?.title)
    }

    @Test fun `invalid tags cannot leave a partially renamed meeting`() {
        val file = store.writeMeeting(meta, "Budget", null, listOf(turn))
        val before = file.readText()
        assertThrows(IllegalArgumentException::class.java) {
            store.updateMetadata(meta.id, "Changed", listOf("x".repeat(49)))
        }
        assertEquals(before, file.readText())
    }
}
