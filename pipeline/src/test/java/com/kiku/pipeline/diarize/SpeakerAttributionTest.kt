package com.kiku.pipeline.diarize

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.speaker.OwnerMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Attribution is pure arithmetic over VAD spans and diarizer spans, so it is testable without a model. The
 * rules it encodes are the ones that caused real bugs in OpenOats: never label by current cluster count, and
 * never turn an uncertain owner match into a confident `You`.
 */
class SpeakerAttributionTest {

    private fun span(startSample: Long, endSample: Long) = SpeechSpan(
        id = "s1/them/$startSample",
        stream = Stream.THEM,
        startSample = startSample,
        endSample = endSample,
        voicedSamples = (endSample - startSample).toInt()
    )

    @Test
    fun `arrival order maps the first raw cluster to Them and the next to Speaker 2`() {
        val labels = ArrivalOrderLabels.assign(listOf(5, 2, 5, 7))
        assertEquals(SpeakerLabel.Them, labels[5])
        assertEquals(SpeakerLabel.Remote(2), labels[2])
        assertEquals(SpeakerLabel.Remote(3), labels[7])
    }

    @Test
    fun `arrival order is stable when a cluster revisits later`() {
        val labels = ArrivalOrderLabels.assign(listOf(3, 1, 3, 1, 9))
        assertEquals(SpeakerLabel.Them, labels[3])
        assertEquals(SpeakerLabel.Remote(2), labels[1])
        assertEquals(SpeakerLabel.Remote(3), labels[9])
        assertEquals(3, labels.size)
    }

    @Test
    fun `an utterance takes the label with the largest overlap`() {
        val utterance = span(0, 32_000) // 0..2 s
        val diarization = listOf(
            SpeakerSpan(0, 500, SpeakerLabel.Them),
            SpeakerSpan(500, 1_900, SpeakerLabel.Remote(2)),
            SpeakerSpan(1_900, 2_000, SpeakerLabel.Remote(3))
        )
        assertEquals(
            SpeakerLabel.Remote(2),
            SpeakerAttribution.labelFor(utterance, diarization)
        )
    }

    @Test
    fun `an utterance outside every diarizer span falls back rather than inventing a speaker`() {
        val utterance = span(0, 16_000)
        val diarization = listOf(SpeakerSpan(20_000, 30_000, SpeakerLabel.Remote(2)))
        assertEquals(SpeakerLabel.Them, SpeakerAttribution.labelFor(utterance, diarization))
    }

    @Test
    fun `a half-open boundary does not leak a neighbouring speaker`() {
        val utterance = span(16_000, 32_000) // exactly 1..2 s
        val diarization = listOf(
            SpeakerSpan(0, 1_000, SpeakerLabel.Remote(3)),
            SpeakerSpan(1_000, 2_000, SpeakerLabel.Them)
        )
        assertEquals(SpeakerLabel.Them, SpeakerAttribution.labelFor(utterance, diarization))
    }

    @Test
    fun `labelsFor returns one label per utterance in order`() {
        val utterances = listOf(span(0, 16_000), span(16_000, 32_000))
        val diarization = listOf(
            SpeakerSpan(0, 1_000, SpeakerLabel.Them),
            SpeakerSpan(1_000, 2_000, SpeakerLabel.Remote(2))
        )
        assertEquals(
            listOf(SpeakerLabel.Them, SpeakerLabel.Remote(2)),
            SpeakerAttribution.labelsFor(utterances, diarization)
        )
    }

    @Test
    fun `an owner match maps to You`() {
        val attribution = SpeakerAttribution.attributeMic(OwnerMatch.Owner(0.9))
        assertEquals(SpeakerLabel.You, attribution.label)
        assertFalse(attribution.uncertain)
    }

    @Test
    fun `a confidently different mic voice maps to the first participant`() {
        val attribution = SpeakerAttribution.attributeMic(OwnerMatch.NotOwner(0.2))
        assertEquals(SpeakerLabel.Remote(2), attribution.label)
        assertFalse(attribution.uncertain)
    }

    @Test
    fun `an uncertain mic voice keeps the fallback label but marks itself uncertain`() {
        val attribution = SpeakerAttribution.attributeMic(OwnerMatch.Uncertain(0.55))
        assertEquals(SpeakerLabel.You, attribution.label)
        assertTrue("the UI must be able to render You? from this", attribution.uncertain)
    }
}
