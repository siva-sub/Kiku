package com.kiku.pipeline.session

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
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

class MeetingSpeakerSwapTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val editor by lazy { MeetingEditor(store) }
    private val remote = SpeakerLabel.Remote(2)
    private val local = SpeakerLabel.Local(1)

    private fun seed(vararg speakers: SpeakerLabel, sessionId: String = "s1") {
        val meta = SessionMeta(sessionId, 1_761_000_000_000, 1_761_003_600_000, phase = SessionPhase.DONE)
        val lines = speakers.mapIndexed { i, speaker ->
            Utterance("u$i", sessionId, Stream.THEM, speaker, "Line $i",
                startMs = i * 1000L, endMs = i * 1000L + 500)
        }
        store.writeMeeting(meta, "Meeting $sessionId", null, lines)
        lines.forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
    }

    @Test
    fun `one swap exchanges every visible turn on both sides and undo clears the notes warning`() {
        seed(remote, local, remote, SpeakerLabel.You, local, remote)
        seed(remote, local, sessionId = "s2")
        val other = store.events("s2")
        assertTrue(editor.hideUtterance("s1", "u4"))
        val echo = store.transcript("s1").last().copy(droppedReason = "echo")
        assertTrue(store.append(SessionEvent.Heard(echo)))
        assertTrue(editor.editTranscript("s1", "u0", "Reader correction"))
        val notes = NotesStore(store)
        val version = NoteVersion("generic", 10, "test", listOf(
            NoteBullet("Reader note", listOf(Citation("u0", 0)), BulletKind.FACT)
        ), transcriptRevision = editor.revision("s1"))
        notes.append("s1", version)
        val before = store.transcript("s1", includeHidden = true)
        val events = store.events("s1")

        assertTrue(editor.swapSpeakers("s1", remote.storageKey, local.storageKey))

        val reopened = SessionStore(tmp.root)
        val after = before.map { line ->
            when (line.id) {
                "u0", "u2" -> line.copy(speaker = local)
                "u1" -> line.copy(speaker = remote)
                else -> line
            }
        }
        assertEquals(after, reopened.transcript("s1", includeHidden = true))
        assertEquals(events, reopened.events("s1").dropLast(1))
        assertEquals(other, reopened.events("s2"))
        assertEquals(version, notes.read("s1").current)
        assertTrue(MeetingEditor(reopened).notesNeedReview("s1"))
        val file = requireNotNull(reopened.fileFor("s1")).readText()
        assertTrue(file.contains("## Notes Review"))
        assertTrue(file.contains("**In-room 1:** Reader correction"))
        assertTrue(editor.undo("s1"))
        assertEquals(before, store.transcript("s1", includeHidden = true))
        assertFalse(editor.notesNeedReview("s1"))
        assertTrue(editor.redo("s1"))
        assertEquals(after, store.transcript("s1", includeHidden = true))
        assertTrue(editor.notesNeedReview("s1"))
    }

    @Test
    fun `same-name people swap by identity and stay fixed across later ASR and new turns`() {
        val first = SpeakerLabel.Named(SpeakerId("first"), "Alex")
        val second = SpeakerLabel.Named(SpeakerId("second"), "Alex")
        seed(first, second, first)
        assertTrue(editor.swapSpeakers("s1", first.storageKey, second.storageKey))
        val original = store.events("s1").filterIsInstance<SessionEvent.Heard>().first().utterance
        assertTrue(store.append(SessionEvent.Heard(original.copy(speaker = remote, text = "final"))))
        assertTrue(store.append(SessionEvent.Heard(original.copy(id = "u3", startMs = 3000, endMs = 3500))))
        val lines = store.transcript("s1")
        assertEquals("final", lines.first().text)
        assertEquals(listOf(second, first, second, first), lines.map { it.speaker })
    }

    @Test
    fun `swaps keep participant links intact and follow later meeting renames and removals`() {
        seed(remote, local)
        val ana = editor.assignNewParticipant("s1", "Ana", SpeakerCorrectionScope.Speaker(remote.storageKey),
            SpeakerId("profile-a"))
        val ben = editor.addParticipant("s1", "Ben", SpeakerId("profile-b"))
        editor.appendManualUtterance("s1", "Manual", 3000, 4000, ben.id)
        val a = SpeakerLabel.LocalParticipant(ana)
        val b = SpeakerLabel.LocalParticipant(ben)
        assertTrue(editor.swapSpeakers("s1", a.storageKey, b.storageKey))
        assertEquals(listOf(b, local, a), store.transcript("s1").map { it.speaker })
        assertEquals(listOf(ana, ben), editor.participants("s1"))
        assertTrue(editor.swapSpeakers("s1", b.storageKey, local.storageKey))
        assertTrue(editor.renameParticipant("s1", ben.id, "Ben B"))
        assertEquals(listOf(local, SpeakerLabel.LocalParticipant(ben.copy(displayName = "Ben B")), a),
            store.transcript("s1").map { it.speaker })
        assertTrue(editor.removeParticipant("s1", ben.id))
        assertEquals(listOf(local, SpeakerLabel.Unassigned, a), store.transcript("s1").map { it.speaker })
    }

    @Test
    fun `same missing hidden-only and uncertain groups cannot bulk edit but explicit turn correction works`() {
        val ambiguous = listOf(SpeakerLabel.Unknown, SpeakerLabel.Overlap, SpeakerLabel.Unassigned,
            SpeakerLabel.MicrophoneOther, SpeakerLabel.UncertainYou, SpeakerLabel.Maybe(SpeakerId("a"), "Ana"))
        seed(remote, local, *ambiguous.toTypedArray())
        val ana = editor.addParticipant("s1", "Ana")
        assertTrue(editor.hideUtterance("s1", "u1"))
        val before = store.events("s1")
        val invalid = ambiguous.map { it.storageKey } + listOf("missing", remote.storageKey, local.storageKey)
        invalid.forEach { key ->
            assertFalse(editor.swapSpeakers("s1", key, remote.storageKey))
            assertFalse(editor.swapSpeakers("s1", remote.storageKey, key))
        }
        ambiguous.forEach { label ->
            val scope = SpeakerCorrectionScope.Speaker(label.storageKey)
            assertFalse(editor.reassignSpeaker("s1", scope, ana.id))
            assertTrue(runCatching { editor.assignNewParticipant("s1", "Ben", scope) }.isFailure)
        }
        assertEquals(before, store.events("s1"))
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u2")), ana.id))
        assertEquals(SpeakerLabel.LocalParticipant(ana), store.transcript("s1").first { it.id == "u2" }.speaker)
    }

    @Test
    fun `speaker corrections never include removed or echo dropped turns`() {
        seed(remote, remote, remote)
        assertTrue(editor.hideUtterance("s1", "u1"))
        assertTrue(store.append(SessionEvent.Heard(store.transcript("s1").last().copy(droppedReason = "echo"))))
        val ana = editor.addParticipant("s1", "Ana")
        assertFalse(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u0", "u1")), ana.id))
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker(remote.storageKey), ana.id))
        assertEquals(listOf(SpeakerLabel.LocalParticipant(ana), remote, remote),
            store.transcript("s1", includeHidden = true).map { it.speaker })
    }

    @Test
    fun `a stale swap request cannot recreate a trashed or deleted meeting`() {
        seed(remote, local)
        assertTrue(SessionTrash(store).move("s1"))
        assertFalse(editor.swapSpeakers("s1", remote.storageKey, local.storageKey))
        assertFalse(editor.swapSpeakers("gone", remote.storageKey, local.storageKey))
        assertFalse(store.jsonl("s1").exists())
        assertFalse(store.jsonl("gone").exists())
    }
}
