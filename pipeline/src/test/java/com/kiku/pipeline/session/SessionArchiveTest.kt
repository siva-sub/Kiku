package com.kiku.pipeline.session

import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val meta = SessionMeta("one", 1_740_000_000_000, phase = SessionPhase.DONE)
    private val line = Utterance("u1", meta.id, Stream.THEM, SpeakerLabel.Them, "Design review",
        startMs = 100, endMs = 900)

    @Before fun seed() {
        store.writeMeeting(meta, "Design", null, listOf(line))
        assertTrue(store.append(SessionEvent.Heard(line)))
    }

    @Test fun `archive persists across restart without exposing the meeting to retrieval or recovery`() {
        store.writeMeeting(meta.copy(id = "two", phase = SessionPhase.DONE), "Other", null, emptyList())
        val original = store.list().single { it.sessionId == meta.id }
        val file = requireNotNull(store.fileFor(meta.id))
        val markdown = file.readText()
        assertTrue(store.isActive(meta.id))
        assertTrue(store.archive(meta.id))
        assertTrue(store.archive(meta.id))

        val reopened = SessionStore(tmp.root)
        assertFalse(reopened.isActive(meta.id))
        assertTrue(reopened.isActive("two"))
        assertEquals(listOf("two"), reopened.list().map { it.sessionId })
        assertEquals(listOf(original), reopened.archived())
        assertTrue(reopened.recoverable().isEmpty())
        assertEquals(markdown, file.readText())
        assertTrue(reopened.unarchive(meta.id))
        assertTrue(reopened.unarchive(meta.id))
        assertTrue(store.isActive(meta.id))
        assertTrue(store.archived().isEmpty())
    }

    @Test fun `crashed meetings stay readable but even unarchiving does not opt them into AI`() {
        store.writeMeeting(meta.copy(phase = SessionPhase.FAILED), "Incomplete", null, listOf(line))
        assertTrue(store.list().single().unfinished)
        assertFalse(store.isActive(meta.id))
        assertTrue(store.availableForAi().isEmpty())
        assertTrue(store.archive(meta.id))
        assertTrue(store.recoverable().isEmpty())
        assertTrue(store.archived().single().unfinished)
        assertTrue(store.unarchive(meta.id))
        assertTrue(store.availableForAi().isEmpty())
        assertEquals(listOf(meta.id), store.recoverable())
    }

    @Test fun `a more recent unfinished journal phase blocks a stale summary until final save`() {
        val summary = store.availableForAi().single()
        assertTrue(store.append(SessionEvent.Phase(meta.id, 1, SessionPhase.SAVING)))
        assertTrue(store.availableForAi().isEmpty())
        assertFalse(store.isActive(summary))
        assertFalse(store.isActive(meta.id))
        assertTrue(store.list().single().unfinished)
        assertThrows(IllegalStateException::class.java) { MeetingEditor(store).snapshot(meta.id) }
        assertTrue(store.append(SessionEvent.Phase(meta.id, 2, SessionPhase.DONE)))
        assertTrue(store.isActive(meta.id))
        assertEquals(listOf(summary), SessionStore(tmp.root).availableForAi())
    }

    @Test fun `completed legacy and idle meetings remain available without a phase journal`() {
        val file = store.writeMeeting(meta.copy(id = "legacy"), "Imported", null, emptyList())
        val legacy = file.readLines().filterNot { it.startsWith("x_kiku_phase:") }
        file.writeText(legacy.joinToString(System.lineSeparator()))
        store.writeMeeting(meta.copy(id = "idle", phase = SessionPhase.IDLE), "Idle", null, emptyList())
        assertEquals(setOf("one", "legacy", "idle"), store.availableForAi().map { it.sessionId }.toSet())
    }

    @Test fun `a saved summary cannot address an archived deleted or replaced meeting`() {
        val saved = store.list().single()
        assertTrue(store.isActive(saved))
        assertTrue(store.archive(meta.id))
        assertFalse(store.isActive(saved))
        assertTrue(store.unarchive(meta.id))
        assertTrue(store.isActive(saved))
        val trash = SessionTrash(store)
        assertTrue(trash.move(meta.id))
        assertTrue(trash.deletePermanently(meta.id))
        assertFalse(store.isActive(saved))
        val replacement = store.writeMeeting(meta.copy(id = "two"), saved.title, null, emptyList())
        assertEquals(saved.fileName, replacement.name)
        assertFalse(store.isActive(saved))
    }

    @Test fun `reader edits and rename stay private until explicitly unarchived`() {
        val notes = NotesStore(store)
        notes.saveMyNotes(meta.id, "First draft")
        assertTrue(store.archive(meta.id))
        assertEquals("First draft", notes.read(meta.id).myNotes)
        notes.saveMyNotes(meta.id, "Updated draft")
        assertTrue(MeetingEditor(store).editTranscript(meta.id, line.id, "Corrected"))
        requireNotNull(store.rename(meta.id, "Reviewed"))
        assertTrue(store.list().isEmpty())
        val saved = store.archived().single()
        assertEquals("Reviewed", saved.title)
        assertTrue(saved.hasMyNotes)
        assertEquals("Updated draft", NotesStore(SessionStore(tmp.root)).read(meta.id).myNotes)
        assertEquals("Corrected", store.transcript(meta.id).single().displayText)
        assertTrue(store.unarchive(meta.id))
        assertEquals(saved, store.list().single())
    }

    @Test fun `trash restores archived privacy and permanent deletion leaves no stale marker`() {
        val trash = SessionTrash(store)
        assertTrue(store.archive(meta.id))
        assertTrue(trash.move(meta.id))
        assertFalse(store.isActive(meta.id))
        assertFalse(store.archive(meta.id))
        assertFalse(store.unarchive(meta.id))
        assertTrue(store.archived().isEmpty())
        assertTrue(SessionTrash(SessionStore(tmp.root)).restore(meta.id))
        assertTrue(store.list().isEmpty())
        assertEquals(meta.id, store.archived().single().sessionId)
        assertTrue(trash.move(meta.id))
        assertTrue(trash.deletePermanently(meta.id))
        assertFalse(store.isActive(meta.id))
        store.writeMeeting(meta, "New", null, emptyList())
        assertTrue(store.isActive(meta.id))
    }

    @Test fun `late capture writes cannot overwrite an archived meeting but restoring a version still works`() {
        val history = TranscriptHistory(store)
        val version = history.list(meta.id).single()
        val next = line.copy(id = "u2", text = "New words")
        history.publish(meta.id, "second", listOf(next), store.transcript(meta.id))
        assertTrue(store.archive(meta.id))
        assertFalse(store.append(SessionEvent.Heard(next.copy(text = "Late"))))
        assertFalse(store.append(SessionEvent.Phase(meta.id, 3, SessionPhase.FAILED)))
        assertThrows(IllegalStateException::class.java) {
            store.writeMeeting(meta, "Late save", null, emptyList())
        }
        assertEquals(next, store.transcript(meta.id).single())
        history.restore(meta.id, version.id)
        assertEquals(line, store.transcript(meta.id).single())
        assertFalse(store.archived().single().unfinished)
    }

    @Test fun `a stale job cannot read notes input or publish results to an archived meeting`() {
        val before = store.transcript(meta.id)
        val history = TranscriptHistory(store)
        val notes = NotesStore(store)
        assertTrue(store.archive(meta.id))
        assertThrows(IllegalStateException::class.java) { MeetingEditor(store).snapshot(meta.id) }
        assertThrows(IllegalStateException::class.java) {
            notes.append(meta.id, NoteVersion("generic", 100, "test", emptyList()))
        }
        assertThrows(IllegalStateException::class.java) {
            history.publish(meta.id, "new", listOf(line.copy(id = "new", text = "Late result")), before)
        }
        assertTrue(notes.read(meta.id).versions.isEmpty())
        assertEquals(before, store.transcript(meta.id))
        assertTrue(store.unarchive(meta.id))
        assertEquals(before, MeetingEditor(store).snapshot(meta.id).transcript)
    }

    @Test fun `missing invalid or partially trashed ids cannot be activated or archived`() {
        assertFalse(store.isActive("../one"))
        assertFalse(store.isActive("missing"))
        assertFalse(store.archive("missing"))
        assertFalse(store.unarchive("missing"))
        val dir = File(tmp.root, "trash/${meta.id}")
        assertTrue(dir.mkdirs())
        val file = requireNotNull(store.fileFor(meta.id))
        val record = TrashRecord(meta.id, "Design", meta.startedAtMs, 123, 1, emptyList(), file.name, TrashState.MOVING)
        assertTrue(TrashJournal.write(dir, record))
        assertEquals(null, store.readerFile(meta.id))
        assertFalse(store.isActive(meta.id))
        assertFalse(store.archive(meta.id))
        assertTrue(store.list().isEmpty())
        assertTrue(store.archived().isEmpty())
    }
}
