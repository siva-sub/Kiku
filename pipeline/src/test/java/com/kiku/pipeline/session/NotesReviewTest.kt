package com.kiku.pipeline.session

import com.kiku.core.ActionItem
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
import com.kiku.pipeline.notes.TranscriptRevision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

/** Notes keep the reader's words and action owners, but their source transcript can go stale. */
class NotesReviewTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Singapore")
    private val meta = SessionMeta("s1", 1_761_000_000_000, 1_761_003_600_000, phase = SessionPhase.DONE)

    private fun line(id: String, text: String, speaker: SpeakerLabel = SpeakerLabel.Them,
                     startMs: Long = 1_000) = Utterance(
        id = id,
        sessionId = "s1",
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = text,
        cleaned = "$text cleaned",
        startMs = startMs,
        endMs = startMs + 500
    )

    private fun setup(): Triple<SessionStore, MeetingEditor, NotesStore> {
        val store = SessionStore(tmp.newFolder(), zone)
        val lines = listOf(line("u1", "one"), line("u2", "two", startMs = 2_000))
        store.writeMeeting(meta.copy(participants = listOf("Ana")), "Meeting", null, lines)
        lines.forEach { store.append(SessionEvent.Heard(it)) }
        return Triple(store, MeetingEditor(store), NotesStore(store))
    }

    private fun appendVersion(notes: NotesStore, editor: MeetingEditor, revision: String? = null) {
        val digest = revision ?: editor.snapshot("s1").revision
        notes.append("s1", NoteVersion(
            templateId = "generic",
            generatedAtMs = 10,
            engine = "test",
            bullets = listOf(
                NoteBullet("one was said", listOf(Citation("u1", 1_000)), BulletKind.FACT),
                NoteBullet("send deck", listOf(Citation("u1", 1_000)), BulletKind.ACTION)
            ),
            actionItems = listOf(ActionItem("send deck", "Ana", "2026-11-01")),
            transcriptRevision = digest
        ))
    }

    @Test
    fun `a version generated from the current transcript does not need review`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)

        assertFalse(editor.notesNeedReview("s1"))
        assertFalse(store.fileFor("s1")?.readText().orEmpty().contains("## Notes Review"))
    }

    @Test
    fun `a speaker correction flags review without rewriting notes or action owners`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)
        val ben = editor.addParticipant("s1", "Ben")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ben.id))

        assertTrue(editor.notesNeedReview("s1"))
        assertTrue(MeetingEditor(store).notesNeedReview("s1"))
        val current = notes.read("s1").current
        assertEquals(listOf("one was said", "send deck"), current?.bullets?.map { it.text })
        assertEquals(listOf(ActionItem("send deck", "Ana", "2026-11-01")), current?.actionItems)
        val content = store.fileFor("s1")?.readText().orEmpty()
        assertTrue(content.contains("## Notes Review"))
        assertTrue(content.contains("[owner:: Ana] [due:: 2026-11-01]"))
        assertTrue(MeetingFile.parse(content).participants.contains("Ana"))
        assertFalse(content.contains("[owner:: Ben]"))
    }

    @Test
    fun `undo back to the generated transcript clears review and the visible warning`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)
        val ben = editor.addParticipant("s1", "Ben")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ben.id)
        assertTrue(editor.notesNeedReview("s1"))

        assertTrue(editor.undo("s1"))
        assertTrue(editor.undo("s1"))
        assertFalse(editor.notesNeedReview("s1"))
        assertFalse(store.fileFor("s1")?.readText().orEmpty().contains("## Notes Review"))
    }

    @Test
    fun `a later final asr record flags review`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)
        store.append(SessionEvent.Heard(line("u1", "one final", startMs = 1_000)))
        assertTrue(editor.notesNeedReview("s1"))
    }

    @Test
    fun `a deliberately regenerated version clears review`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)
        val ben = editor.addParticipant("s1", "Ben")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ben.id)
        assertTrue(editor.notesNeedReview("s1"))

        appendVersion(notes, editor)
        assertFalse(editor.notesNeedReview("s1"))
        assertFalse(store.fileFor("s1")?.readText().orEmpty().contains("## Notes Review"))
    }

    @Test
    fun `a hidden turn leaves the notes snapshot and flags review`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)
        assertTrue(editor.hideUtterance("s1", "u1"))

        assertTrue(editor.notesNeedReview("s1"))
        assertFalse(editor.snapshot("s1").transcript.any { it.id == "u1" })
        assertFalse(store.fileFor("s1")?.readText().orEmpty().contains("one cleaned"))
    }

    @Test
    fun `a legacy version without a digest is clean until a correction then conservatively dirty`() {
        val (_, editor, notes) = setup()
        appendVersion(notes, editor, revision = null)
        assertFalse(editor.notesNeedReview("s1"))

        val ben = editor.addParticipant("s1", "Ben")
        assertTrue(editor.notesNeedReview("s1"))
        editor.undo("s1")
        assertFalse(editor.notesNeedReview("s1"))
    }

    @Test
    fun `a snapshot exposes the canonical notes input and its digest`() {
        val (_, editor, _) = setup()
        val ana = editor.addParticipant("s1", "Ana")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id)
        val snapshot = editor.snapshot("s1")

        assertEquals(listOf("Ana"), snapshot.participants)
        assertEquals(snapshot.transcript, editor.snapshot("s1").transcript)
        assertEquals(TranscriptRevision.of(snapshot.transcript, snapshot.participants), snapshot.revision)
        assertEquals(snapshot.revision, editor.revision("s1"))
        editor.renameParticipant("s1", ana.id, "Ana Sales")
        assertNotEquals(snapshot.revision, editor.revision("s1"))
    }

    @Test
    fun `restoring an older version compares that version's digest`() {
        val (_, editor, notes) = setup()
        appendVersion(notes, editor, revision = "old-digest")
        appendVersion(notes, editor, revision = editor.snapshot("s1").revision)
        assertFalse(editor.notesNeedReview("s1"))

        notes.restore("s1", 0)
        assertTrue(editor.notesNeedReview("s1"))
        notes.restore("s1", 1)
        assertFalse(editor.notesNeedReview("s1"))
    }

    @Test
    fun `private metadata removal leaves the visible review warning`() {
        val (store, editor, notes) = setup()
        appendVersion(notes, editor)
        val ben = editor.addParticipant("s1", "Ben")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ben.id)
        val raw = store.fileFor("s1")?.readText().orEmpty()
        val stripped = raw.lines().filterNot { it.startsWith("x_kiku_note_versions:") }.joinToString("\n")
        val parsed = MeetingFile.parse(stripped)
        assertTrue(parsed.sections["Notes Review"]?.isNotBlank() == true)
        assertTrue(parsed.sections["Summary"]?.contains("one was said") == true)
    }

    @Test
    fun `participant identity is preserved through snapshot and participant read`() {
        val (_, editor, _) = setup()
        val ana = editor.addParticipant("s1", "Ana", SpeakerId("profile-a"))
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u2")), ana.id))
        assertEquals(ana, editor.participants("s1").single())
        assertEquals("participant:${ana.id}", editor.snapshot("s1").transcript.first { it.id == "u2" }
            .speaker.storageKey)
    }
}
