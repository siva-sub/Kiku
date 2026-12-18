package com.kiku.app.ui.session

import com.kiku.core.CleanupStatus
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingEditTextTest {

    @Test
    fun `a timecode accepts seconds minutes and hours`() {
        assertEquals(90_000L, parseTimecode("1:30"))
        assertEquals(90_000L, parseTimecode("0:01:30"))
        assertEquals(90_000L, parseTimecode("90"))
        assertNull(parseTimecode(""))
        assertNull(parseTimecode("1:90"))
        assertNull(parseTimecode("-1"))
        assertNull(parseTimecode("one:thirty"))
    }

    @Test
    fun `manual turn validation names the first problem`() {
        assertInvalid(checkManualTurn("", 0, 1_000, null))
        assertInvalid(checkManualTurn("A line", null, 1_000, null))
        assertInvalid(checkManualTurn("A line", 2_000, 2_000, null))
        assertEquals(ManualTurnCheck.Valid, checkManualTurn("A line", 0, 1_000, null))
        val tooLate = checkManualTurn("A line", 0, 61_000, 60_000)
        assertTrue(tooLate is ManualTurnCheck.Invalid)
        assertEquals(
            "End time is past the recorded audio (1:00).",
            (tooLate as ManualTurnCheck.Invalid).message
        )
    }

    @Test
    fun `scope choices offer selected turns and the whole speaker with counts`() {
        val transcript = listOf(
            line("u1", SpeakerLabel.Them),
            line("u2", SpeakerLabel.Them),
            line("u3", SpeakerLabel.Named(SpeakerId("ana"), "Ana"))
        )
        val choices = speakerScopeChoices(setOf("u1"), transcript)
        assertEquals(2, choices.size)
        assertEquals("Selected turns (1)", choices[0].label)
        assertTrue(choices[0].enabled)
        assertEquals(SpeakerCorrectionScope.Utterances(setOf("u1")), choices[0].scope)
        assertEquals("All 2 turns from Them in this meeting", choices[1].label)
        assertEquals(2, choices[1].count)
        assertTrue(choices[1].enabled)
        assertEquals(SpeakerCorrectionScope.Speaker("them"), choices[1].scope)

        val mixed = speakerScopeChoices(setOf("u1", "u3"), transcript)
        assertEquals("Selected turns (2)", mixed[0].label)
        assertEquals(2, mixed[0].count)
        assertFalse(mixed[1].enabled)
        assertNull(mixed[1].scope)
    }

    @Test
    fun `a single ambiguous turn stays assignable but cannot target every turn of that category`() {
        val labels = listOf(SpeakerLabel.Unknown, SpeakerLabel.Overlap, SpeakerLabel.Unassigned,
            SpeakerLabel.MicrophoneOther, SpeakerLabel.UncertainYou, SpeakerLabel.Maybe(SpeakerId("ana"), "Ana"))
        labels.forEach { speaker ->
            val transcript = listOf(line("u1", speaker), line("u2", speaker), line("u3", SpeakerLabel.You))
            val choices = speakerScopeChoices(setOf("u1"), transcript)
            assertEquals(SpeakerCorrectionScope.Utterances(setOf("u1")), choices[0].scope)
            assertFalse(choices[1].enabled)
            assertNull(choices[1].scope)
            assertNull(speakerSwapOptions(setOf("u1"), transcript))
        }
    }

    @Test
    fun `swap preview counts visible turns by key and requires a distinct target and a single source`() {
        val alex = SpeakerLabel.Named(SpeakerId("alex-1"), "Alex")
        val other = SpeakerLabel.Named(SpeakerId("alex-2"), "Alex")
        val transcript = listOf(
            line("u1", alex), line("u2", other), line("u3", alex),
            line("u4", other).copy(hiddenByUser = true), line("u5", alex).copy(droppedReason = "echo"),
            line("u6", SpeakerLabel.Unknown), line("u7", SpeakerLabel.Overlap), line("u8", SpeakerLabel.Local(3))
        )
        val options = requireNotNull(speakerSwapOptions(setOf("u1"), transcript))
        assertEquals(alex.storageKey, options.source.key)
        assertEquals(2, options.source.count)
        assertEquals(listOf(other.storageKey, "local_3"), options.targets.map { it.key })
        assertEquals(listOf(1, 1), options.targets.map { it.count })
        assertTrue(options.source.label != options.targets.first().label)
        assertEquals(2, speakerScopeChoices(setOf("u1"), transcript)[1].count)
        assertNull(speakerSwapOptions(setOf("u1", "u2"), transcript))
        assertNull(speakerSwapOptions(setOf("u4"), transcript))
        assertNull(speakerSwapOptions(setOf("u1"), transcript.take(1)))
    }

    @Test
    fun `merge choices count concrete voices and offer unused meeting participants once`() {
        val alex = SpeakerLabel.Named(SpeakerId("alex"), "Alex")
        val other = MeetingParticipant("empty", "s1", "Alex")
        val ana = MeetingParticipant("ana", "s1", "Ana")
        val transcript = listOf(
            line("u1", alex), line("u2", alex), line("u3", SpeakerLabel.LocalParticipant(ana)),
            line("u4", alex).copy(hiddenByUser = true), line("u5", alex).copy(droppedReason = "echo"),
            line("u6", SpeakerLabel.Unknown), line("u7", SpeakerLabel.Overlap),
            line("u8", SpeakerLabel.Maybe(SpeakerId("ben"), "Ben")), line("u9", SpeakerLabel.Them)
        )
        val tracks = speakerTracks(transcript, listOf(ana, other))
        assertEquals(listOf("person:alex", "participant:ana", "them", "participant:empty"), tracks.map { it.key })
        assertEquals(listOf(2, 1, 1, 0), tracks.map { it.count })
        assertTrue(tracks.first().label != tracks.last().label)
        assertNull(tracks.last().firstStamp)
    }

    @Test
    fun `provenance distinguishes edited added and imported turns`() {
        assertEquals(TurnProvenance.EDITED, turnProvenance(line("u1", SpeakerLabel.You).copy(correctedText = "fixed")))
        assertEquals(
            TurnProvenance.ADDED,
            turnProvenance(line("u2", SpeakerLabel.You).copy(source = UtteranceSource.MANUAL))
        )
        assertEquals(
            TurnProvenance.IMPORTED,
            turnProvenance(line("u3", SpeakerLabel.You).copy(source = UtteranceSource.IMPORTED))
        )
        assertEquals(TurnProvenance.NONE, turnProvenance(line("u4", SpeakerLabel.You)))
        assertEquals("edited", provenanceLabel(TurnProvenance.EDITED))
        assertEquals("added", provenanceLabel(TurnProvenance.ADDED))
        assertEquals("imported", provenanceLabel(TurnProvenance.IMPORTED))
        assertNull(provenanceLabel(TurnProvenance.NONE))
    }

    @Test
    fun `citation notice is honest about audio undo and hidden sources`() {
        val transcript = listOf(line("u1", SpeakerLabel.You))
        assertEquals(CitationSourceState.VISIBLE, citationSourceState("u1", transcript))
        assertEquals(CitationSourceState.NOT_VISIBLE, citationSourceState("gone", transcript))
        assertEquals(
            "This cited line was removed from view. Audio jumps to its saved timestamp; Undo may restore it.",
            citationNotice(hidden = true, hasAudio = true, canUndo = true)
        )
        assertEquals(
            "This cited line is not visible in the transcript. This meeting kept no audio. The citation's " +
                "ID and timestamp are still shown.",
            citationNotice(hidden = false, hasAudio = false, canUndo = true)
        )
        assertTrue(citationNotice(hidden = false, hasAudio = true, canUndo = false).contains("Audio jumps"))
    }

    @Test
    fun `participant labels keep the meeting scope explicit`() {
        assertEquals("Unknown (no participant)", participantScopeLabel(null))
        assertEquals("Ana · this meeting", participantScopeLabel("Ana"))
    }

    @Test
    fun `selection toggles a stable turn id`() {
        assertEquals(setOf("u1"), toggleSelection(emptySet(), "u1"))
        assertEquals(emptySet<String>(), toggleSelection(setOf("u1"), "u1"))
        assertEquals(setOf("u1", "u2"), toggleSelection(setOf("u1"), "u2"))
    }

    private fun assertInvalid(check: ManualTurnCheck) {
        assertTrue(check is ManualTurnCheck.Invalid)
    }

    private fun line(id: String, speaker: SpeakerLabel): Utterance = Utterance(
        id = id,
        sessionId = "s1",
        stream = Stream.THEM,
        speaker = speaker,
        text = "text",
        cleanupStatus = CleanupStatus.COMPLETED,
        startMs = 0,
        endMs = 1_000
    )
}
