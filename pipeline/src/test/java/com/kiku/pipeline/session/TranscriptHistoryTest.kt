package com.kiku.pipeline.session

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.MeetingParticipant
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.RawWordTiming
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class TranscriptHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val id = "session-a"
    private val meta = SessionMeta(id, 1_740_000_000_000, 1_740_000_030_000, finalModelId = "first",
        phase = SessionPhase.DONE)
    private val first = Utterance("u1", id, Stream.THEM, SpeakerLabel.Them, "Original words",
        startMs = 1_001, endMs = 1_999, rawWordTimings = listOf(RawWordTiming("Original", 16_020, 23_420)))
    private val second = first.copy(id = "u2", text = "Replayed words", rawWordTimings = emptyList())
    private val store by lazy { SessionStore(tmp.root) }
    private val history by lazy { TranscriptHistory(store) }
    private val editor by lazy { MeetingEditor(store) }
    private val notes by lazy { NotesStore(store) }
    private val file get() = requireNotNull(store.fileFor(id))
    private fun versions() = history.list(id)
    private fun publish(line: Utterance = second) = history.publish(id, "second", listOf(line), store.transcript(id))

    @Before fun seed() {
        store.writeMeeting(meta, "Meeting", null, listOf(first))
        assertTrue(store.append(SessionEvent.Heard(first)))
    }

    @Test fun `publishing replaces projected turns and keeps private restorable original across restart`() {
        val original = versions().single()
        assertTrue(original.current)
        assertEquals("first", original.model)
        val audit = store.jsonl(id).readText()
        publish()
        val reopened = SessionStore(tmp.root)
        val versions = TranscriptHistory(reopened).list(id)
        assertEquals(original.copy(current = false), versions.first())
        assertEquals(2, versions.size)
        val active = versions.single { it.current }
        assertNotEquals(original.id, active.id)
        assertEquals("second", active.model)
        assertEquals(1, active.lineCount)
        assertTrue(active.preview.contains(second.text))
        assertTrue(active.createdAtMs > 0)
        assertEquals(listOf(second), reopened.transcript(id))
        assertEquals(listOf(second), MeetingEditor(reopened).snapshot(id).transcript)
        assertTrue(store.jsonl(id).readText().startsWith(audit))
        assertFalse(file.readText().contains(first.text))
        TranscriptHistory(reopened).restore(id, original.id)
        assertEquals(listOf(first), store.transcript(id))
        assertFalse(file.readText().contains(second.text))
        assertEquals(original, history.list(id).single { it.current })
    }

    @Test fun `each version keeps its edits hidden turns and undo history when switching back and forth`() {
        val ana = editor.assignNewParticipant(id, "Ana", SpeakerCorrectionScope.Utterances(setOf(first.id)),
            SpeakerId("ana-profile"))
        val manual = editor.appendManualUtterance(id, "Typed", 2_001, 2_300, ana.id)
        assertTrue(editor.editTranscript(id, manual.id, "Typed correction"))
        assertTrue(editor.hideUtterance(id, first.id))
        val original = store.transcript(id, includeHidden = true)
        assertFalse(versions().single().preview.contains(first.text))
        publish(second.copy(speaker = SpeakerLabel.LocalParticipant(ana)))
        assertEquals(listOf(second.text, "Typed correction"), store.transcript(id).map { it.displayText })
        assertEquals(listOf(ana), editor.participants(id))
        assertFalse(editor.canUndo(id))
        assertTrue(editor.editTranscript(id, second.id, "Second correction"))
        val edited = store.transcript(id)
        val (a, b) = versions()
        assertTrue(b.preview.contains("Second correction"))
        history.restore(id, a.id)
        assertEquals(original, store.transcript(id, includeHidden = true))
        assertTrue(editor.undo(id))
        assertTrue(editor.editTranscript(id, first.id, "New original correction"))
        val revised = store.transcript(id)
        history.restore(id, b.id)
        assertEquals(edited, store.transcript(id))
        assertTrue(editor.undo(id))
        assertEquals(second.text, store.transcript(id).first().text)
        assertTrue(editor.redo(id))
        assertEquals(edited, store.transcript(id))
        history.restore(id, a.id)
        assertEquals(revised, store.transcript(id))
        assertEquals(2, versions().size)
    }

    @Test fun `switching preserves latest roster meeting content phase and notes and recomputes review`() {
        val ana = editor.addParticipant(id, "Ana")
        notes.append(id, NoteVersion("generic", 42, "test", listOf(NoteBullet("Call",
            listOf(Citation(first.id, 1_001)), BulletKind.ACTION)), actionItems = listOf(ActionItem("Call", "Ana")),
            transcriptRevision = editor.revision(id)))
        publish()
        assertTrue(editor.notesNeedReview(id))
        assertTrue(file.readText().contains("## Notes Review"))
        store.rename(id, "Renamed")
        file.appendText("\n## Appendix\n\nKeep this.\n")
        notes.saveMyNotes(id, "Do not touch")
        notes.editBullet(id, 0, "Revised action")
        val saved = notes.read(id)
        val phase = SessionEvent.Phase(id, 99, SessionPhase.DONE, "retained")
        assertTrue(store.append(phase))
        history.restore(id, versions().first().id)
        assertFalse(editor.notesNeedReview(id))
        assertFalse(file.readText().contains("## Notes Review"))
        assertEquals(saved, notes.read(id))
        assertEquals("Keep this.", MeetingFile.parse(file.readText()).sections["Appendix"])
        assertEquals("Renamed", store.metadata(id)?.title?.text)
        assertTrue(editor.renameParticipant(id, ana.id, "Ann"))
        history.restore(id, versions().last().id)
        assertEquals("Ann", editor.participants(id).single().displayName)
        assertEquals(phase, store.events(id).filterIsInstance<SessionEvent.Phase>().last())
        assertEquals(saved, notes.read(id))
        assertTrue(file.readText().contains("[owner:: Ana]"))
    }

    @Test fun `stale or invalid results never change either artifact`() {
        val expected = store.transcript(id)
        assertTrue(editor.editTranscript(id, first.id, "A late change"))
        val trail = store.jsonl(id).readText()
        val content = file.readText()
        assertThrows(IllegalStateException::class.java) { history.publish(id, "late", listOf(second), expected) }
        val foreign = MeetingParticipant("ana", "other", "Ana")
        val invalid = listOf(emptyList(), listOf(second, second), listOf(second.copy(sessionId = "other")),
            listOf(second.copy(speaker = SpeakerLabel.LocalParticipant(foreign))), listOf(second.copy(id = "")),
            listOf(second.copy(startMs = -1)), listOf(second.copy(endMs = second.startMs)),
            listOf(second.copy(text = " ")))
        for (batch in invalid) assertThrows(IllegalArgumentException::class.java) {
            history.publish(id, "second", batch, store.transcript(id))
        }
        assertThrows(IllegalArgumentException::class.java) { history.restore(id, "../another") }
        assertThrows(IllegalArgumentException::class.java) { history.list("../outside") }
        assertEquals(trail, store.jsonl(id).readText())
        assertEquals(content, file.readText())
    }

    @Test fun `trash owns the history and unpublished sessions cannot be created by a late job`() {
        publish()
        val before = versions()
        val trash = SessionTrash(store)
        assertTrue(trash.move(id))
        assertTrue(versions().isEmpty())
        assertTrue(runCatching { history.restore(id, before.first().id) }.isFailure)
        assertTrue(runCatching { history.publish(id, "late", listOf(second), emptyList()) }.isFailure)
        assertFalse(store.jsonl(id).exists())
        assertTrue(trash.restore(id))
        assertEquals(before, versions())
        history.restore(id, before.first().id)
        assertEquals(listOf(first), store.transcript(id))
        assertTrue(trash.move(id))
        assertTrue(trash.deletePermanently(id))
        assertTrue(versions().isEmpty())
    }

    @Test fun `symlinked journal cannot direct writes outside this meeting`() {
        val journal = store.jsonl(id)
        val other = journal.copyTo(File(tmp.root, "other"))
        val saved = other.readText()
        assertTrue(journal.delete())
        Files.createSymbolicLink(journal.toPath(), other.toPath())
        assertTrue(runCatching { history.publish(id, "new", listOf(second), listOf(first)) }.isFailure)
        assertEquals(saved, other.readText())
    }

    @Test fun `a corrupt or foreign activation cannot be restored over the current edit`() {
        publish()
        val (a, b) = versions()
        history.restore(id, a.id)
        assertTrue(editor.editTranscript(id, first.id, "latest correction"))
        val before = file.readText()
        val journal = store.jsonl(id)
        val original = journal.readText()
        for (bad in listOf(original.replace(second.text, "wrong"), original.replace(id, "other"))) {
            assertNotEquals(original, bad)
            journal.writeText(bad)
            assertTrue(runCatching { history.restore(id, b.id) }.isFailure)
            assertEquals(before, file.readText())
            assertEquals(bad, journal.readText())
        }
    }

    @Test fun `a valid final journal line without newline stays separate from a publication`() {
        val trail = store.jsonl(id)
        trail.writeText(trail.readText().trimEnd())
        publish()
        assertEquals(listOf(second), store.transcript(id))
        history.restore(id, versions().first().id)
        assertEquals(listOf(first), store.transcript(id))
    }

    @Test fun `a damaged tail must not prevent opening a legacy meeting or invite a destructive switch`() {
        store.jsonl(id).appendText("{\"type\":\"heard\"")
        assertTrue(versions().single().current)
        assertEquals(listOf(first), store.transcript(id))
        val before = file.readText()
        assertTrue(runCatching { publish() }.isFailure)
        assertEquals(before, file.readText())
    }

    @Test fun `a failed markdown commit never exposes its prepared version even on retry`() {
        val before = file.readText()
        val blocked = File(file.parentFile, ".${file.name}.tmp")
        assertTrue(blocked.mkdir())
        assertTrue(runCatching { publish() }.isFailure)
        assertEquals(before, file.readText())
        assertTrue(blocked.delete())
        assertEquals(listOf(first), store.transcript(id))
        assertEquals(1, versions().size)
        publish()
        assertEquals(2, versions().size)
        assertEquals(listOf(second), store.transcript(id))
    }

    @Test fun `an archived markdown-only transcript is not lost on the first switch`() {
        assertTrue(store.jsonl(id).delete())
        val original = store.transcript(id)
        publish()
        assertEquals(listOf(second), store.transcript(id))
        history.restore(id, versions().first().id)
        assertEquals(original, store.transcript(id))
    }

    @Test fun `an inactive version follows the current meeting roster after a merge`() {
        val ana = editor.assignNewParticipant(id, "Ana", SpeakerCorrectionScope.Utterances(setOf(first.id)))
        val ben = editor.addParticipant(id, "Ben")
        publish(second.copy(speaker = SpeakerLabel.LocalParticipant(ana)))
        assertTrue(editor.mergeParticipants(id, ana.id, ben.id))
        history.restore(id, versions().first().id)
        assertEquals(listOf(ben), editor.participants(id))
        assertEquals(SpeakerLabel.LocalParticipant(ben), store.transcript(id).single().speaker)
        assertFalse(editor.canUndo(id))
    }

    @Test fun `a mismatched journal cannot prevent recovery of unrelated meetings`() {
        publish()
        val other = meta.copy(id = "other", phase = SessionPhase.FAILED)
        store.writeMeeting(other, "Another", null, emptyList())
        val trail = store.jsonl(id)
        trail.writeText(trail.readText().replace(second.text, "tampered"))
        assertEquals(listOf(other.id), store.recoverable())
    }

    @Test fun `a legacy note without a source digest still gets a review banner on a rerun`() {
        notes.append(id, NoteVersion("generic", 42, "legacy", listOf(NoteBullet("Original",
            listOf(Citation(first.id, 1_001)), BulletKind.FACT))))
        publish()
        assertTrue(editor.notesNeedReview(id))
        assertTrue(file.readText().contains("## Notes Review"))
        history.restore(id, versions().first().id)
        assertFalse(editor.notesNeedReview(id))
    }

    @Test fun `foreign ids cannot select even an otherwise valid transcript version`() {
        publish()
        store.writeMeeting(meta.copy(id = "other"), "Another", null, emptyList())
        history.publish("other", "third", listOf(second.copy(sessionId = "other")), emptyList())
        for (version in history.list("other")) {
            assertThrows(IllegalArgumentException::class.java) { history.restore(id, version.id) }
        }
        assertEquals(listOf(second), store.transcript(id))
    }

    @Test fun `the exported roster omits speakers that appear only in an inactive transcript`() {
        val alice = SpeakerLabel.Named(SpeakerId("alice"), "Alice")
        publish(second.copy(speaker = alice))
        assertTrue("Alice" in MeetingFile.parse(file.readText()).participants)
        history.restore(id, versions().first().id)
        assertFalse(file.readText().contains("Alice"))
    }

    @Test fun `two jobs with the same expected transcript cannot both publish`() {
        val expected = store.transcript(id)
        val gate = java.util.concurrent.CountDownLatch(1)
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val jobs = (1..2).map { index -> workers.submit<Boolean> {
                gate.await()
                val batch = listOf(second.copy(id = "run-$index"))
                runCatching { TranscriptHistory(store).publish(id, "run-$index", batch, expected) }.isSuccess
            } }
            gate.countDown()
            assertEquals(1, jobs.count { it.get(5, java.util.concurrent.TimeUnit.SECONDS) })
            assertEquals(2, versions().size)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun `an interrupted publication cannot select an uncommitted transcript or steal later edits`() {
        publish()
        val committed = file.readText()
        val saved = versions()
        publish(second.copy(id = "u3", text = "orphan"))
        file.writeText(committed)
        assertEquals(saved, versions())
        assertTrue(editor.editTranscript(id, second.id, "Further edits"))
        val revised = store.transcript(id)
        publish(second.copy(id = "u4", text = "retry"))
        assertEquals(3, versions().size)
        history.restore(id, saved.last().id)
        assertEquals(revised, store.transcript(id))
    }
}
