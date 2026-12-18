package com.kiku.app.controller

import com.kiku.core.CaptureTier
import com.kiku.core.MeetingParticipant
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.diarize.SpeakerSpan
import com.kiku.pipeline.speaker.OwnerMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicSpeakerLabelsTest {
    @Test
    fun `only an actual mic-only recording uses mic clustering`() {
        assertTrue(MicSpeakerLabels.appliesTo(CaptureTier.MIC_ONLY, setOf(Stream.ME)))
        assertFalse(MicSpeakerLabels.appliesTo(CaptureTier.MIC_ONLY, setOf(Stream.THEM)))
        assertFalse(MicSpeakerLabels.appliesTo(CaptureTier.MIC_ONLY, setOf(Stream.ME, Stream.THEM)))
        assertFalse(MicSpeakerLabels.appliesTo(CaptureTier.PRIVILEGED, setOf(Stream.ME)))
    }

    @Test
    fun `anonymous clusters stay local and change only the speaker`() {
        val first = line("a", 0, 1_000).copy(cleaned = "clean", correctedText = "corrected")
        val second = line("b", 1_000, 2_000)
        val repeat = line("c", 2_000, 3_000)
        val remote = line("playback", 0, 1_000).copy(stream = Stream.THEM, speaker = SpeakerLabel.Remote(2))
        val labels = MicSpeakerLabels(listOf(
            SpeakerSpan(2_000, 3_000, SpeakerLabel.Them),
            SpeakerSpan(1_000, 2_000, SpeakerLabel.Remote(2)),
            SpeakerSpan(0, 1_000, SpeakerLabel.Them)
        ), emptyList(), emptyMap())

        assertEquals(listOf(
            first.copy(speaker = SpeakerLabel.Local(1)),
            second.copy(speaker = SpeakerLabel.Local(2)),
            repeat.copy(speaker = SpeakerLabel.Local(1)),
            remote
        ), labels.apply(listOf(first, second, repeat, remote)))
    }

    @Test
    fun `missing evidence does not turn a decoded microphone line into You`() {
        val spanDecode = line("span", 10, 1_000)
        val timedDecode = line("timed", 2_000, 2_700)
        val labels = MicSpeakerLabels(emptyList(), listOf(spanDecode.copy(speaker = SpeakerLabel.MicrophoneOther)),
            mapOf(spanDecode.id to OwnerMatch.Uncertain(0.0)))

        assertEquals(listOf(SpeakerLabel.MicrophoneOther, SpeakerLabel.Unknown),
            labels.apply(listOf(spanDecode, timedDecode)).map { it.speaker })
    }

    @Test
    fun `competing windows and sparse or double-counted coverage stay unknown`() {
        val lines = listOf(line("simultaneous", 0, 1_000), line("boundary", 1_000, 2_000),
            line("sparse", 2_000, 3_000), line("empty", 3_500, 3_500))
        val labels = MicSpeakerLabels(listOf(
            SpeakerSpan(0, 1_000, SpeakerLabel.Them),
            SpeakerSpan(250, 750, SpeakerLabel.Remote(2)),
            SpeakerSpan(1_000, 1_500, SpeakerLabel.Them),
            SpeakerSpan(1_500, 2_000, SpeakerLabel.Remote(2)),
            SpeakerSpan(2_000, 2_500, SpeakerLabel.Them),
            SpeakerSpan(2_100, 2_500, SpeakerLabel.Them)
        ), emptyList(), emptyMap())

        assertEquals(lines.map { it.copy(speaker = SpeakerLabel.Unknown) }, labels.apply(lines))
    }

    @Test
    fun `explicit and owner identities survive without inferring owner elsewhere`() {
        val participant = SpeakerLabel.LocalParticipant(MeetingParticipant("ana", "session", "Ana"))
        val person = line("ana", 0, 1_000).copy(speaker = participant)
        val owner = line("owner", 1_000, 2_000).copy(speaker = SpeakerLabel.MicrophoneOther)
        val unproven = line("unproven", 2_000, 3_000)
        val explicit = line("unassigned", 3_000, 4_000).copy(speaker = SpeakerLabel.Unassigned)
        val labels = MicSpeakerLabels(listOf(
            SpeakerSpan(0, 1_000, SpeakerLabel.Remote(2)),
            SpeakerSpan(500, 800, SpeakerLabel.Them),
            SpeakerSpan(1_000, 3_000, SpeakerLabel.Them),
            SpeakerSpan(3_000, 4_000, SpeakerLabel.Remote(2))
        ), listOf(person, owner, explicit), mapOf(owner.id to OwnerMatch.Owner(0.9)))

        assertEquals(listOf(participant, SpeakerLabel.You, SpeakerLabel.Unknown, SpeakerLabel.Unassigned),
            labels.apply(listOf(person, owner, unproven, explicit)).map { it.speaker })
    }

    @Test
    fun `timed lines inherit containing strong evidence but not a mixed window`() {
        val owner = line("owner", 0, 1_000)
        val other = line("other", 1_000, 2_000).copy(speaker = SpeakerLabel.MicrophoneOther)
        val timed = line("sentence", 100, 900)
        val mixed = line("mixed", 500, 1_500)
        val labels = MicSpeakerLabels(emptyList(), listOf(owner, other), emptyMap())

        assertEquals(listOf(timed, mixed.copy(speaker = SpeakerLabel.Unknown)), labels.apply(listOf(timed, mixed)))
    }

    @Test
    fun `final clusters preserve an existing local ordinal and do not reuse it for another voice`() {
        val known = line("known", 0, 1_000).copy(speaker = SpeakerLabel.Local(1))
        val unknown = line("unknown", 1_000, 2_000)
        val repeat = line("repeat", 2_000, 3_000)
        val labels = MicSpeakerLabels(listOf(
            SpeakerSpan(0, 1_000, SpeakerLabel.Remote(2)),
            SpeakerSpan(1_000, 2_000, SpeakerLabel.Them),
            SpeakerSpan(2_000, 3_000, SpeakerLabel.Remote(2))
        ), listOf(known), emptyMap())

        assertEquals(listOf(known, unknown.copy(speaker = SpeakerLabel.Local(2)),
            repeat.copy(speaker = known.speaker)), labels.apply(listOf(known, unknown, repeat)))
    }

    @Test
    fun `dropped mic evidence neither changes nor supplies an anchor`() {
        val dropped = line("dropped", 0, 1_000).copy(droppedReason = "already dropped")
        val kept = line("kept", 1_000, 2_000)
        val labels = MicSpeakerLabels(listOf(SpeakerSpan(0, 2_000, SpeakerLabel.Them)), listOf(dropped), emptyMap())

        assertEquals(listOf(dropped, kept.copy(speaker = SpeakerLabel.Local(1))), labels.apply(listOf(dropped, kept)))
    }

    private fun line(id: String, startMs: Long, endMs: Long) = Utterance(
        id, "session", Stream.ME, SpeakerLabel.You, "unchanged raw $id", startMs = startMs, endMs = endMs
    )
}
