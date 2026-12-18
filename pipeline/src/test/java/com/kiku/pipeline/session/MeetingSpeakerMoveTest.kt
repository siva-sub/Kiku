package com.kiku.pipeline.session

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeetingSpeakerMoveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val editor by lazy { MeetingEditor(store) }
    private val remote = SpeakerLabel.Remote(2)
    private val local = SpeakerLabel.Local(1)
    private val alex = SpeakerLabel.Named(SpeakerId("a"), "Alex")

    private fun seed(vararg speakers: SpeakerLabel, session: String = "s1") {
        val meta = SessionMeta(session, 1_761_000_000_000, 1_761_003_600_000, phase = SessionPhase.DONE)
        val lines = speakers.mapIndexed { i, label ->
            Utterance("u$i", session, Stream.THEM, label, "Line $i", startMs = i * 1000L, endMs = i * 1000L + 500)
        }
        store.writeMeeting(meta, "Meeting $session", null, lines)
        lines.forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
    }

    @Test
    fun `merging raw tracks moves just the visible source turns in one undoable meeting edit`() {
        seed(remote, local, remote, remote, remote, SpeakerLabel.Unknown)
        seed(remote, local, session = "s2")
        val other = store.events("s2")
        assertTrue(editor.hideUtterance("s1", "u3"))
        val echo = store.transcript("s1").first { it.id == "u4" }.copy(droppedReason = "echo")
        assertTrue(store.append(SessionEvent.Heard(echo)))
        assertTrue(editor.editTranscript("s1", "u0", "Correction"))
        val notes = NotesStore(store)
        val version = NoteVersion("generic", 10, "test", listOf(
            NoteBullet("Keep citation", listOf(Citation("u0", 0)), BulletKind.FACT)
        ), transcriptRevision = editor.revision("s1"))
        notes.append("s1", version)
        val before = store.transcript("s1", includeHidden = true)
        val journal = store.events("s1")

        assertTrue(editor.moveSpeaker("s1", remote.storageKey, local.storageKey))
        val reopened = SessionStore(tmp.root)
        val after = before.map { if (it.id in setOf("u0", "u2")) it.copy(speaker = local) else it }
        assertEquals(after, reopened.transcript("s1", includeHidden = true))
        assertEquals(journal, reopened.events("s1").dropLast(1))
        assertEquals(other, reopened.events("s2"))
        assertTrue(editor.participants("s1").isEmpty())
        assertEquals(version, notes.read("s1").current)
        assertTrue(editor.notesNeedReview("s1"))
        assertTrue(requireNotNull(reopened.fileFor("s1")).readText().contains("**In-room 1:** Correction"))
        assertTrue(editor.undo("s1"))
        assertEquals(before, store.transcript("s1", includeHidden = true))
        assertFalse(editor.notesNeedReview("s1"))
        assertTrue(editor.redo("s1"))
        assertEquals(after, store.transcript("s1", includeHidden = true))
    }

    @Test
    fun `remove label keeps speech and does not expose the previous identity after a merge`() {
        seed(remote, alex, remote, SpeakerLabel.Them)
        assertTrue(editor.moveSpeaker("s1", remote.storageKey, alex.storageKey))
        val merged = store.transcript("s1")
        assertEquals(listOf(alex, alex, alex, SpeakerLabel.Them), merged.map { it.speaker })
        assertTrue(editor.moveSpeaker("s1", alex.storageKey, null))
        val expected = merged.map { if (it.speaker == alex) it.copy(speaker = SpeakerLabel.Unassigned) else it }
        assertEquals(expected, SessionStore(tmp.root).transcript("s1"))
        assertTrue(requireNotNull(store.fileFor("s1")).readText().contains("**Unknown:** Line 0"))
        assertTrue(editor.undo("s1"))
        assertEquals(merged, store.transcript("s1"))
        assertTrue(editor.redo("s1"))
        assertEquals(expected, store.transcript("s1"))
    }

    @Test
    fun `moves use current keys after swaps and freeze turn ids across new ASR`() {
        val other = SpeakerLabel.Named(SpeakerId("b"), "Alex")
        seed(remote, alex, other, SpeakerLabel.You, SpeakerLabel.Them)
        assertTrue(editor.swapSpeakers("s1", remote.storageKey, alex.storageKey))
        assertTrue(editor.moveSpeaker("s1", remote.storageKey, other.storageKey))
        assertTrue(editor.moveSpeaker("s1", SpeakerLabel.You.storageKey, SpeakerLabel.Them.storageKey))
        val raw = store.events("s1").filterIsInstance<SessionEvent.Heard>()[1].utterance
        assertTrue(store.append(SessionEvent.Heard(raw.copy(speaker = local, text = "Final"))))
        val later = raw.copy(id = "new", speaker = remote, startMs = 5000, endMs = 5500)
        assertTrue(store.append(SessionEvent.Heard(later)))
        val lines = SessionStore(tmp.root).transcript("s1")
        assertEquals("Final", lines[1].text)
        assertEquals(listOf(alex, other, other, SpeakerLabel.Them, SpeakerLabel.Them, remote), lines.map { it.speaker })
    }

    @Test
    fun `empty roster target keeps its profile and follows later rename and removal`() {
        seed(SpeakerLabel.Them, remote)
        val participant = editor.addParticipant("s1", "Ana", SpeakerId("profile"))
        val target = SpeakerLabel.LocalParticipant(participant)
        assertTrue(editor.moveSpeaker("s1", SpeakerLabel.Them.storageKey, target.storageKey))
        assertTrue(editor.moveSpeaker("s1", remote.storageKey, target.storageKey))
        assertEquals(listOf(target, target), SessionStore(tmp.root).transcript("s1").map { it.speaker })
        assertTrue(editor.renameParticipant("s1", participant.id, "Ann"))
        val renamed = SpeakerLabel.LocalParticipant(participant.copy(displayName = "Ann"))
        assertTrue(store.transcript("s1").all { it.speaker == renamed })
        assertTrue(editor.removeParticipant("s1", participant.id))
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.Unassigned })
    }

    @Test
    fun `uncertain stale same and foreign keys never write an edit`() {
        val uncertain = listOf(SpeakerLabel.Unknown, SpeakerLabel.Overlap, SpeakerLabel.Unassigned,
            SpeakerLabel.MicrophoneOther, SpeakerLabel.UncertainYou, SpeakerLabel.Maybe(SpeakerId("a"), "Alex"))
        seed(remote, local, *uncertain.toTypedArray())
        seed(alex, session = "s2")
        assertTrue(editor.hideUtterance("s1", "u1"))
        val foreign = SpeakerLabel.LocalParticipant(editor.addParticipant("s2", "Ana"))
        val journal = store.events("s1")
        for (label in uncertain + listOf(local, alex, foreign)) {
            assertFalse(editor.moveSpeaker("s1", label.storageKey, remote.storageKey))
            assertFalse(editor.moveSpeaker("s1", label.storageKey, null))
            assertFalse(editor.moveSpeaker("s1", remote.storageKey, label.storageKey))
        }
        assertFalse(editor.moveSpeaker("s1", remote.storageKey, remote.storageKey))
        assertEquals(journal, store.events("s1"))
        assertTrue(SessionTrash(store).move("s1"))
        assertFalse(editor.moveSpeaker("s1", remote.storageKey, null))
        assertFalse(editor.moveSpeaker("gone", remote.storageKey, null))
        assertFalse(store.jsonl("s1").exists())
        assertFalse(store.jsonl("gone").exists())
    }
}
