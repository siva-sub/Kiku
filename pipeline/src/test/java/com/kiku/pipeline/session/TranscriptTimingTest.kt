package com.kiku.pipeline.session

import com.kiku.core.RawWordTiming
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TranscriptIndex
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

class TranscriptTimingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val id = "meeting"
    private val meta = SessionMeta(id, 1_740_000_000_000, 1_740_000_010_000, phase = SessionPhase.DONE)
    private val first = Utterance("first", id, Stream.THEM, SpeakerLabel.Them, "raw",
        startMs = 1_000, endMs = 1_950, rawWordTimings = listOf(RawWordTiming("raw", 16_010, 23_421)))
    private val next = Utterance("next", id, Stream.ME, SpeakerLabel.You, "neighbor",
        startMs = 2_000, endMs = 4_000)
    private val store by lazy { SessionStore(tmp.root) }
    private val editor by lazy { MeetingEditor(store) }

    @Before fun seed() {
        store.writeMeeting(meta, "Meeting", null, listOf(first, next))
        assertTrue(store.append(SessionEvent.Heard(first)))
        assertTrue(store.append(SessionEvent.Heard(next)))
    }

    @Test fun `a correction reorders only the projection and preserves raw words edited text and participant`() {
        val ana = editor.assignNewParticipant(id, "Ana", SpeakerCorrectionScope.Utterances(setOf(first.id)))
        assertTrue(editor.editTranscript(id, first.id, "corrected"))
        val before = store.transcript(id)
        val revision = editor.revision(id)
        val audit = store.jsonl(id).readText()
        assertTrue(editor.retimeTranscript(id, first.id, 3_123, 4_567))
        val moved = before.first().copy(startMs = 3_123, endMs = 4_567)
        val reopened = SessionStore(tmp.root)
        val edits = MeetingEditor(reopened)
        assertEquals(listOf(next, moved), reopened.transcript(id))
        assertEquals(listOf(ana), edits.participants(id))
        assertEquals(3_123L, TranscriptIndex(reopened.transcript(id)).seekTarget(first.id))
        assertNotEquals(revision, edits.revision(id))
        val rendered = MeetingFile.parse(requireNotNull(reopened.fileFor(id)).readText())
        assertEquals(listOf("00:00:02", "00:00:03"), rendered.transcript.map { it.stamp })
        assertEquals("corrected", rendered.transcript.last().text)
        assertTrue(reopened.jsonl(id).readText().startsWith(audit))
        assertEquals(listOf(first, next), reopened.events(id).filterIsInstance<SessionEvent.Heard>().map { it.utterance })
        assertTrue(edits.undo(id))
        assertEquals(before, reopened.transcript(id))
        assertEquals(revision, edits.revision(id))
        assertTrue(edits.redo(id))
        assertEquals(listOf(next, moved), reopened.transcript(id))
    }

    @Test fun `inline wording and range persist and undo together as one operation`() {
        assertTrue(editor.editTranscript(id, first.id, "previous correction"))
        val previous = store.transcript(id)
        val before = store.events(id)
        assertTrue(editor.retimeTranscript(id, first.id, 3_210, 4_321, corrected = "  one inline edit  "))
        val reopened = SessionStore(tmp.root)
        val edit = reopened.events(id).drop(before.size).single() as MeetingEditEvent
        assertEquals(MeetingEditKind.RETIME_TRANSCRIPT, edit.kind)
        assertEquals("one inline edit", edit.text)
        val changed = listOf(next, first.copy(startMs = 3_210, endMs = 4_321, correctedText = "one inline edit"))
        assertEquals(changed, reopened.transcript(id))
        assertTrue(MeetingEditor(reopened).undo(id))
        assertEquals(previous, SessionStore(tmp.root).transcript(id))
        assertTrue(MeetingEditor(SessionStore(tmp.root)).redo(id))
        assertEquals(changed, store.transcript(id))
        assertTrue(editor.retimeTranscript(id, first.id, 500, 1_500))
        assertEquals("one inline edit", store.transcript(id).first().displayText)
    }

    @Test fun `inline save rejects blanks and skips unchanged values but accepts text with the same range`() {
        val before = store.events(id)
        assertThrows(IllegalArgumentException::class.java) {
            editor.retimeTranscript(id, first.id, 0, 100, "  ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            editor.retimeTranscript(id, first.id, 500, 500, "invalid time")
        }
        assertTrue(editor.retimeTranscript(id, first.id, first.startMs, first.endMs, first.displayText))
        assertEquals(before, store.events(id))
        assertTrue(editor.retimeTranscript(id, first.id, first.startMs, first.endMs, "new wording"))
        assertEquals(first.copy(correctedText = "new wording"), store.transcript(id).first())
        assertTrue(editor.undo(id))
        assertEquals(first, store.transcript(id).first())
        assertFalse(editor.canUndo(id))
    }

    @Test fun `manual turn allows a new range without a recorded duration and no-op keeps redo`() {
        val manual = "typed"
        store.writeMeeting(meta.copy(id = manual, endedAtMs = meta.startedAtMs), "Typed", null, emptyList())
        val typed = editor.appendManualUtterance(manual, "Note", 1_000, 2_000)
        assertTrue(editor.retimeTranscript(manual, typed.id, 0, 50_123))
        assertEquals(typed.copy(startMs = 0, endMs = 50_123), store.transcript(manual).single())
        assertTrue(editor.undo(manual))
        val trail = store.events(manual)
        assertTrue(editor.retimeTranscript(manual, typed.id, 1_000, 2_000))
        assertEquals(trail, store.events(manual))
        assertTrue(editor.canRedo(manual))
        assertTrue(editor.retimeTranscript(manual, typed.id, 1_000, 2_001))
        assertFalse(editor.canRedo(manual))
        assertEquals(typed.copy(endMs = 2_001), store.transcript(manual).single())
    }

    @Test fun `later ASR does not override timing and stacked corrections undo to the latest raw range`() {
        assertTrue(editor.retimeTranscript(id, first.id, next.startMs, 2_876))
        val updated = first.copy(text = "new ASR", startMs = 900, endMs = 1_999)
        assertTrue(store.append(SessionEvent.Heard(updated)))
        val sameStart = updated.copy(startMs = next.startMs, endMs = 2_876)
        assertEquals(listOf(sameStart, next), store.transcript(id))
        assertTrue(editor.retimeTranscript(id, first.id, 5_000, 5_001))
        assertEquals(listOf(next, updated.copy(startMs = 5_000, endMs = 5_001)), store.transcript(id))
        assertTrue(editor.undo(id))
        assertEquals(listOf(sameStart, next), store.transcript(id))
        assertTrue(editor.undo(id))
        assertEquals(listOf(updated, next), store.transcript(id))
        assertFalse(editor.canUndo(id))
    }

    @Test fun `timing edits and their undo stacks stay local even when the same id occurs in two versions`() {
        val history = TranscriptHistory(store)
        val originalId = history.list(id).single().id
        assertTrue(editor.retimeTranscript(id, first.id, 0, 1_211))
        val original = store.transcript(id)
        val fresh = first.copy(text = "fresh", rawWordTimings = emptyList())
        history.publish(id, "new model", listOf(fresh), original)
        val freshId = history.list(id).single { it.current }.id
        assertEquals(listOf(fresh), store.transcript(id))
        assertFalse(editor.canUndo(id))
        assertTrue(editor.retimeTranscript(id, fresh.id, 5_432, 10_000))
        history.restore(id, originalId)
        assertEquals(original, store.transcript(id))
        assertTrue(editor.undo(id))
        assertEquals(listOf(first, next), store.transcript(id))
        history.restore(id, freshId)
        assertEquals(fresh.copy(startMs = 5_432, endMs = 10_000), store.transcript(id).single())
        assertTrue(editor.undo(id))
        assertEquals(fresh, store.transcript(id).single())
        history.restore(id, originalId)
        assertTrue(editor.redo(id))
        assertEquals(original, store.transcript(id))
    }

    @Test fun `invalid ranges and unavailable turns cannot write operations or change the meeting`() {
        assertTrue(editor.hideUtterance(id, next.id))
        assertTrue(store.append(SessionEvent.Heard(next.copy(id = "echo", droppedReason = "echo"))))
        val journal = store.jsonl(id).readText()
        val meeting = requireNotNull(store.fileFor(id)).readText()
        for ((start, end) in listOf(-1L to 1L, 10L to 10L, 10L to 9L, 0L to 10_001L)) {
            assertThrows(IllegalArgumentException::class.java) { editor.retimeTranscript(id, first.id, start, end) }
        }
        for (target in listOf("missing", next.id, "echo")) {
            assertFalse(editor.retimeTranscript(id, target, 0, 1))
        }
        assertEquals(journal, store.jsonl(id).readText())
        assertEquals(meeting, requireNotNull(store.fileFor(id)).readText())
    }
}
