package com.kiku.pipeline.session

import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

/** Corrections are append-only, outrank later ASR, and never rewrite the raw Heard audit. */
class MeetingEditorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Singapore")
    private val meta = SessionMeta("s1", 1_761_000_000_000, 1_761_003_600_000, phase = SessionPhase.DONE)

    private fun newStore() = SessionStore(tmp.newFolder(), zone)

    private fun line(
        id: String,
        text: String,
        speaker: SpeakerLabel = SpeakerLabel.Them,
        startMs: Long = 1_000,
        sessionId: String = "s1"
    ) = Utterance(
        id = id,
        sessionId = sessionId,
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = text,
        cleaned = "$text cleaned",
        cleanupStatus = CleanupStatus.COMPLETED,
        startMs = startMs,
        endMs = startMs + 500
    )

    private fun seeded(vararg lines: Utterance): Pair<SessionStore, MeetingEditor> {
        val store = newStore()
        store.writeMeeting(meta, "Meeting", null, lines.toList())
        lines.forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
        return store to MeetingEditor(store)
    }

    private fun MeetingEditor.speakerOf(store: SessionStore, id: String): SpeakerLabel =
        store.transcript("s1", includeHidden = true).first { it.id == id }.speaker

    @Test
    fun `participants are added renamed and removed in this meeting only`() {
        val (store, editor) = seeded(line("u1", "hello"))
        val ana = editor.addParticipant("s1", "Ana", SpeakerId("profile-a"))

        assertEquals(listOf("Ana"), editor.participants("s1").map { it.displayName })
        assertEquals("s1", ana.sessionId)
        assertEquals(SpeakerId("profile-a"), ana.profileId)
        assertTrue(editor.renameParticipant("s1", ana.id, "Ana Sales"))
        assertEquals(listOf("Ana Sales"), editor.participants("s1").map { it.displayName })
        assertTrue(MeetingFile.parse(store.fileFor("s1")?.readText().orEmpty()).participants.contains("Ana Sales"))
        assertTrue(editor.removeParticipant("s1", ana.id))
        assertTrue(editor.participants("s1").isEmpty())
        assertFalse(editor.removeParticipant("s1", ana.id))
    }

    @Test
    fun `a duplicate display name fails clearly and a shared profile link does not merge identities`() {
        val (_, editor) = seeded(line("u1", "hello"))
        val first = editor.addParticipant("s1", "Ana", SpeakerId("profile-a"))
        val thrown = runCatching { editor.addParticipant("s1", " ana ", SpeakerId("profile-a")) }
            .exceptionOrNull()
        assertTrue("a duplicate name must be a clear failure", thrown is IllegalArgumentException)

        val second = editor.addParticipant("s1", "Ana (Acme)", SpeakerId("profile-a"))
        assertNotEquals(first.id, second.id)
        assertTrue(editor.renameParticipant("s1", first.id, "Ana (Beta)"))
        assertEquals(
            listOf("Ana (Beta)", "Ana (Acme)"),
            editor.participants("s1").map { it.displayName }
        )
    }

    @Test
    fun `a selected turn correction survives a later final asr heard with the same id`() {
        val (store, editor) = seeded(line("u1", "live text"), line("u2", "other", startMs = 2_000))
        val ana = editor.addParticipant("s1", "Ana")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id))

        assertTrue(store.append(SessionEvent.Heard(
            line("u1", "final text", SpeakerLabel.Named(SpeakerId("auto"), "Ana"), startMs = 1_000)
        )))

        val transcript = store.transcript("s1")
        assertEquals("final text", transcript.first { it.id == "u1" }.text)
        assertEquals(SpeakerLabel.LocalParticipant(ana), transcript.first { it.id == "u1" }.speaker)
        assertEquals(SpeakerLabel.Them, transcript.first { it.id == "u2" }.speaker)
        assertEquals("live text", (store.events("s1").first() as SessionEvent.Heard).utterance.text)
    }

    @Test
    fun `a whole speaker correction resolves stable ids and outranks later automatic identification`() {
        val (store, editor) = seeded(
            line("u1", "one"), line("u2", "two", startMs = 2_000), line("u3", "three", SpeakerLabel.Remote(2), 3_000)
        )
        val ana = editor.addParticipant("s1", "Ana")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker("them"), ana.id))
        assertTrue(store.append(SessionEvent.Heard(
            line("u1", "one final", SpeakerLabel.Named(SpeakerId("auto"), "Auto Ana"), 1_000)
        )))

        val transcript = store.transcript("s1")
        assertEquals(SpeakerLabel.LocalParticipant(ana), transcript.first { it.id == "u1" }.speaker)
        assertEquals(SpeakerLabel.LocalParticipant(ana), transcript.first { it.id == "u2" }.speaker)
        assertEquals(SpeakerLabel.Remote(2), transcript.first { it.id == "u3" }.speaker)
    }

    @Test
    fun `merge and unassign keep spoken content as unknown`() {
        val (store, editor) = seeded(line("u1", "one"), line("u2", "two", SpeakerLabel.Remote(2), 2_000))
        val ana = editor.addParticipant("s1", "Ana")
        val ben = editor.addParticipant("s1", "Ben")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker("them"), ana.id))
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker("remote_2"), ben.id))
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker("participant:${ben.id}"), ana.id))
        assertTrue(editor.removeParticipant("s1", ben.id))
        assertEquals(
            listOf("one cleaned", "two cleaned"),
            store.transcript("s1").map { it.displayText }
        )
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.LocalParticipant(ana) })

        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Speaker("participant:${ana.id}"), null))
        assertEquals(
            listOf("one cleaned", "two cleaned"),
            store.transcript("s1").map { it.displayText }
        )
        assertTrue(store.transcript("s1").all { it.speaker == SpeakerLabel.Unassigned })
    }

    @Test
    fun `renaming one participant changes only its assigned turns`() {
        val (store, editor) = seeded(
            line("u1", "one"), line("u2", "two", SpeakerLabel.Remote(2), 2_000),
            line("u3", "three", SpeakerLabel.Named(SpeakerId("auto"), "Ana"), 3_000)
        )
        val ana = editor.addParticipant("s1", "Ana")
        val ben = editor.addParticipant("s1", "Ben")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id)
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u2")), ben.id)

        assertTrue(editor.renameParticipant("s1", ana.id, "Ana Sales"))

        assertEquals("Ana Sales", editor.speakerOf(store, "u1").display)
        assertEquals("Ben", editor.speakerOf(store, "u2").display)
        assertEquals("Ana", editor.speakerOf(store, "u3").display)
    }

    @Test
    fun `edits and hides preserve raw asr and undo redo restore the projection`() {
        val (store, editor) = seeded(line("u1", "raw text"))
        assertTrue(editor.editTranscript("s1", "u1", "reader text"))
        assertTrue(editor.hideUtterance("s1", "u1"))

        assertTrue(store.transcript("s1").isEmpty())
        val visible = store.transcript("s1", includeHidden = true).single()
        assertEquals("raw text", visible.text)
        assertEquals("reader text", visible.displayText)
        assertTrue(visible.hiddenByUser)
        assertEquals("raw text", store.events("s1").filterIsInstance<SessionEvent.Heard>().single().utterance.text)

        assertTrue(editor.undo("s1"))
        assertEquals("reader text", store.transcript("s1").single().displayText)
        assertTrue(editor.undo("s1"))
        assertEquals("raw text cleaned", store.transcript("s1").single().displayText)
        assertFalse(editor.canUndo("s1"))
        assertTrue(editor.canRedo("s1"))

        assertTrue(editor.redo("s1"))
        assertEquals("reader text", store.transcript("s1").single().displayText)
    }

    @Test
    fun `one saved selection hides only its turns after final ASR and one undo restores them all`() {
        val (store, editor) = seeded(line("u1", "live"), line("u2", "keep", startMs = 2_000))
        val manual = editor.appendManualUtterance("s1", "typed", 3_000, 3_500)
        assertTrue(editor.editTranscript("s1", "u1", "reader correction"))
        val before = store.events("s1")
        assertTrue(editor.hideUtterances("s1", setOf(manual.id, "u1")))
        assertEquals(before, store.events("s1").dropLast(1))
        val rendered = MeetingFile.parse(requireNotNull(store.fileFor("s1")).readText())
        assertEquals(listOf("keep cleaned"), rendered.transcript.map { it.text })
        assertTrue(store.append(SessionEvent.Heard(line("u1", "final"))))

        assertEquals(listOf("u2"), store.transcript("s1").map { it.id })
        val audit = store.transcript("s1", includeHidden = true)
        assertEquals(listOf("u1", manual.id), audit.filter { it.hiddenByUser }.map { it.id })
        assertEquals("final", audit.first().text)
        assertEquals("reader correction", audit.first().displayText)
        assertTrue(editor.undo("s1"))
        assertEquals(audit.map { it.copy(hiddenByUser = false) }, store.transcript("s1"))
        assertTrue(editor.redo("s1"))
        assertEquals(listOf("u2"), store.transcript("s1").map { it.id })
    }

    @Test
    fun `an empty or partly unavailable selection cannot remove any turns or consume redo`() {
        val (store, editor) = seeded(line("u1", "keep"), line("u2", "hidden"),
            line("u3", "dropped").copy(droppedReason = "echo"))
        val foreign = line("other", "other meeting", sessionId = "s2")
        store.writeMeeting(meta.copy(id = "s2"), "Other", null, listOf(foreign))
        assertTrue(store.append(SessionEvent.Heard(foreign)))
        assertTrue(editor.hideUtterance("s1", "u2"))
        assertTrue(editor.editTranscript("s1", "u1", "correction"))
        assertTrue(editor.undo("s1"))
        val journal = store.jsonl("s1").readText()
        val meeting = requireNotNull(store.fileFor("s1")).readText()

        assertFalse(editor.hideUtterances("s1", emptySet()))
        for (unavailable in listOf("", "u2", "u3", "missing", foreign.id)) {
            assertFalse(editor.hideUtterances("s1", setOf("u1", unavailable)))
        }
        assertEquals(journal, store.jsonl("s1").readText())
        assertEquals(meeting, requireNotNull(store.fileFor("s1")).readText())
        assertEquals(listOf(foreign), store.transcript("s2"))
        assertTrue(editor.redo("s1"))
    }

    @Test
    fun `a new edit clears the redo stack`() {
        val (store, editor) = seeded(line("u1", "raw"))
        val ana = editor.addParticipant("s1", "Ana")
        editor.editTranscript("s1", "u1", "first")
        assertTrue(editor.undo("s1"))
        assertTrue(editor.canRedo("s1"))

        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id))
        assertFalse(editor.canRedo("s1"))
        assertEquals("raw cleaned", store.transcript("s1").single().displayText)
    }

    @Test
    fun `a hidden turn can be shown again`() {
        val (store, editor) = seeded(line("u1", "raw"))
        assertTrue(editor.hideUtterance("s1", "u1"))
        assertTrue(store.transcript("s1").isEmpty())
        assertTrue(editor.hideUtterance("s1", "u1", hidden = false))
        assertFalse(store.transcript("s1").single().hiddenByUser)
    }

    @Test
    fun `undo and redo refuse when no operation is available`() {
        val (_, editor) = seeded(line("u1", "raw"))
        assertFalse(editor.canUndo("s1"))
        assertFalse(editor.undo("s1"))
        assertFalse(editor.canRedo("s1"))
        assertFalse(editor.redo("s1"))
    }

    @Test
    fun `a manual utterance is stable source manual and validates ids and timestamps`() {
        val (store, editor) = seeded(line("u1", "raw"))
        val ana = editor.addParticipant("s1", "Ana")
        val manual = editor.appendManualUtterance("s1", "typed in by the reader", 5_000, 6_000, ana.id)

        assertEquals(UtteranceSource.MANUAL, manual.source)
        assertEquals("typed in by the reader", manual.displayText)
        assertEquals("s1", manual.sessionId)
        assertEquals(manual.id, store.transcript("s1").first { it.id == manual.id }.id)
        assertTrue(store.events("s1").none { it is SessionEvent.Heard && it.utterance.id == manual.id })
        assertEquals(SpeakerLabel.LocalParticipant(ana), store.transcript("s1").first { it.id == manual.id }.speaker)
        val unassigned = editor.appendManualUtterance("s1", "unassigned turn", 7_000, 8_000)
        assertEquals(SpeakerLabel.Unassigned, store.transcript("s1").first { it.id == unassigned.id }.speaker)

        assertTrue(runCatching { editor.appendManualUtterance("s1", "bad", 10, 10) }.isFailure)
        assertTrue(runCatching { editor.appendManualUtterance("s1", "bad", -1, 10) }.isFailure)
        assertTrue(runCatching { editor.appendManualUtterance("s1", " ", 1, 2) }.isFailure)
        assertTrue(runCatching { editor.appendManualUtterance("s1", "x", 1, 2, "missing") }.isFailure)
        assertEquals("edge turn", editor.appendManualUtterance("s1", "edge turn", 3_599_000, 3_600_000).text)
        assertTrue(runCatching {
            editor.appendManualUtterance("s1", "past the recording", 3_600_001, 3_600_002)
        }.isFailure)
    }

    @Test
    fun `a manual meeting without recorded audio accepts the reader's chosen timestamps`() {
        val store = newStore()
        val manualMeta = SessionMeta("manual", 1_000_000, endedAtMs = null, phase = SessionPhase.DONE)
        store.writeMeeting(manualMeta, "Manual", null, emptyList())
        val manual = MeetingEditor(store).appendManualUtterance(
            "manual", "future note", 9_000_000, 9_000_001
        )

        assertEquals(UtteranceSource.MANUAL, manual.source)
        assertEquals(9_000_000, manual.startMs)
    }

    @Test
    fun `an id from another meeting is refused rather than reinterpreted`() {
        val store = newStore()
        store.writeMeeting(meta, "One", null, listOf(line("u1", "one")))
        store.append(SessionEvent.Heard(line("u1", "one")))
        store.writeMeeting(meta.copy(id = "s2", title = null), "Two", null,
            listOf(line("u-other", "other", sessionId = "s2")))
        store.append(SessionEvent.Heard(line("u-other", "other", sessionId = "s2")))
        val editor = MeetingEditor(store)
        val ana = editor.addParticipant("s1", "Ana")

        assertFalse(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u-other")), ana.id))
        assertFalse(editor.editTranscript("s1", "u-other", "rewritten"))
        assertFalse(editor.hideUtterance("s1", "u-other"))
        assertEquals("other cleaned", store.transcript("s2").single().displayText)
    }

    @Test
    fun `the meeting file reflects the projection while the raw heard audit stays untouched`() {
        val (store, editor) = seeded(line("u1", "raw one"), line("u2", "raw two", startMs = 2_000))
        val ana = editor.addParticipant("s1", "Ana")
        editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1", "u2")), ana.id)
        editor.editTranscript("s1", "u1", "corrected one")

        val file = store.fileFor("s1")?.readText().orEmpty()
        assertTrue(file.contains("corrected one"))
        assertTrue(file.contains("**Ana:**"))
        assertTrue(MeetingFile.parse(file).participants.contains("Ana"))
        assertEquals("raw one", (store.events("s1")[0] as SessionEvent.Heard).utterance.text)

        assertTrue(editor.hideUtterance("s1", "u2"))
        val hiddenFile = store.fileFor("s1")?.readText().orEmpty()
        assertFalse(hiddenFile.contains("raw two"))
        assertTrue(store.transcript("s1", includeHidden = true).any { it.id == "u2" })
    }

    @Test
    fun `legacy named events still label raw turns until a local assignment overrides`() {
        val (store, editor) = seeded(line("u1", "one"))
        assertTrue(store.append(SessionEvent.Named("s1", 9_000, "them", "Auto Ana", "person-auto")))
        assertEquals("Auto Ana", store.transcript("s1").single().speaker.display)

        val ana = editor.addParticipant("s1", "Ana")
        assertTrue(editor.reassignSpeaker("s1", SpeakerCorrectionScope.Utterances(setOf("u1")), ana.id))
        assertEquals(SpeakerLabel.LocalParticipant(ana), store.transcript("s1").single().speaker)
        assertTrue(editor.undo("s1"))
        assertEquals("Auto Ana", store.transcript("s1").single().speaker.display)
    }

    @Test
    fun `undo and redo keep operation ids unique and append only`() {
        val (store, editor) = seeded(line("u1", "raw"))
        editor.addParticipant("s1", "Ana")
        editor.editTranscript("s1", "u1", "one")
        editor.undo("s1")
        editor.redo("s1")

        val ids = store.events("s1").filterIsInstance<MeetingEditEvent>().map { it.opId }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(1, store.events("s1").count { it is SessionEvent.Heard })
    }
}
