package com.kiku.pipeline.diarize

import com.kiku.pipeline.diarize.OverlapDiarizationScore152.Counts
import com.kiku.pipeline.diarize.OverlapDiarizationScore152.Span
import com.kiku.pipeline.diarize.OverlapDiarizationScore152.Turn
import com.kiku.pipeline.diarize.OverlapDiarizationScore152.score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverlapDiarizationScore152Test {
    @Test fun `scores the union of unsorted half-open UEM ranges including reference silence`() {
        val report = score(
            reference = listOf(Turn("A", 2, 7)),
            predicted = listOf(Turn("x", 1, 11), Turn("not scored", 5, 8)),
            uem = listOf(Span(8, 10), Span(4, 5), Span(0, 4), Span(3, 5))
        )
        assertEquals(7L, report.scoredSamples)
        assertEquals(3L, report.referenceSpeakerSamples)
        assertEquals(3L, report.falseSpeakerSamples)
        assertEquals(0L, report.missedSpeakerSamples)
        assertEquals(0L, report.confusedSpeakerSamples)
        assertEquals(Counts(3, 0, 3), report.vad)
        assertEquals(1.0, report.der ?: error("missing DER"), 0.0)
        assertEquals(0.5, report.jer ?: error("missing JER"), 0.0)
        assertEquals(mapOf("x" to "A"), report.speakerMapping)
    }

    @Test fun `overlap counts simultaneous speakers but duplicate and adjacent turns cannot multiply one label`() {
        val report = score(
            reference = listOf(Turn("A", 0, 4), Turn("A", 1, 7), Turn("B", 4, 10), Turn("A", 7, 10)),
            predicted = listOf(Turn("x", 0, 8), Turn("x", 6, 10), Turn("y", 6, 10)),
            uem = listOf(Span(0, 10))
        )
        assertEquals(16L, report.referenceSpeakerSamples)
        assertEquals(2L, report.missedSpeakerSamples)
        assertEquals(0L, report.falseSpeakerSamples)
        assertEquals(0L, report.confusedSpeakerSamples)
        assertEquals(Counts(10, 0, 0), report.vad)
        assertEquals(Counts(4, 2, 0), report.overlap)
        assertEquals(2.0 / 16, report.der ?: error("missing DER"), 0.0)
        assertEquals(1.0 / 6, report.jer ?: error("missing JER"), 1e-12)
    }

    @Test fun `optimizes DER globally rather than assigning the largest coincidence first`() {
        val report = score(
            reference = listOf(Turn("A", 0, 17), Turn("B", 17, 25)),
            predicted = listOf(Turn("x", 0, 9), Turn("y", 9, 17), Turn("x", 17, 25)),
            uem = listOf(Span(0, 25))
        )
        assertEquals(mapOf("x" to "B", "y" to "A"), report.speakerMapping)
        assertEquals(9L, report.confusedSpeakerSamples)
    }

    @Test fun `JER independently optimizes macro Jaccard even when its mapping increases DER`() {
        val report = score(
            reference = listOf(Turn("A", 0, 2), Turn("B", 2, 9)),
            predicted = listOf(Turn("y", 0, 2), Turn("x", 2, 4), Turn("y", 4, 9)),
            uem = listOf(Span(0, 9))
        )
        assertEquals(mapOf("y" to "B"), report.speakerMapping)
        assertEquals(4L, report.confusedSpeakerSamples)
        assertEquals(mapOf("y" to "A", "x" to "B"), report.jerSpeakerMapping)
        assertEquals(mapOf("A" to 5.0 / 7, "B" to 5.0 / 7), report.jerByReferenceSpeaker)
        assertEquals(5.0 / 7, report.jer ?: error("missing JER"), 1e-12)
    }

    @Test fun `unknown counts as detected speech and overlap but may never claim identity`() {
        val report = score(
            reference = listOf(Turn("A", 0, 8)),
            predicted = listOf(Turn(null, 2, 10), Turn(null, 3, 5), Turn("x", 6, 8)),
            uem = listOf(Span(0, 9))
        )
        assertEquals(7L, report.unknownSpeakerSamples)
        assertEquals(Counts(6, 2, 1), report.vad)
        assertEquals(Counts(0, 0, 2), report.overlap)
        assertEquals(2L, report.missedSpeakerSamples)
        assertEquals(3L, report.falseSpeakerSamples)
        assertEquals(4L, report.confusedSpeakerSamples)
        assertEquals(mapOf("x" to "A"), report.speakerMapping)
        assertEquals(mapOf("x" to "A"), report.jerSpeakerMapping)
        assertEquals(0.75, report.jer ?: error("missing JER"), 0.0)
        assertEquals(9.0 / 8, report.der ?: error("missing DER"), 0.0)
    }

    @Test fun `no reference makes rates undefined but keeps known and unknown false alarms`() {
        val report = score(emptyList(), listOf(Turn("x", 2, 8), Turn(null, 7, 9)), listOf(Span(0, 10)))
        assertEquals(0L, report.referenceSpeakerSamples)
        assertEquals(8L, report.falseSpeakerSamples)
        assertEquals(2L, report.unknownSpeakerSamples)
        assertEquals(Counts(0, 0, 7), report.vad)
        assertEquals(Counts(0, 0, 1), report.overlap)
        assertEquals(emptyMap<String, Double>(), report.jerByReferenceSpeaker)
        assertNull(report.der)
        assertNull(report.jer)
    }

    @Test fun `no predictions score full misses and unscored reference speakers do not dilute JER`() {
        val report = score(listOf(Turn("A", 1, 3), Turn("outside", 6, 7)), emptyList(), listOf(Span(0, 5)))
        assertEquals(2L, report.referenceSpeakerSamples)
        assertEquals(2L, report.missedSpeakerSamples)
        assertEquals(Counts(0, 2, 0), report.vad)
        assertEquals(mapOf("A" to 1.0), report.jerByReferenceSpeaker)
        assertEquals(1.0, report.der ?: error("missing DER"), 0.0)
        assertEquals(1.0, report.jer ?: error("missing JER"), 0.0)
    }

    @Test fun `unmatched reference speaker has unit JER when labels are fewer than reference speakers`() {
        val report = score(
            listOf(Turn("A", 0, 3), Turn("B", 3, 4)), listOf(Turn("x", 0, 4)), listOf(Span(0, 4))
        )
        assertEquals(mapOf("x" to "A"), report.jerSpeakerMapping)
        assertEquals(mapOf("A" to 0.25, "B" to 1.0), report.jerByReferenceSpeaker)
        assertEquals(0.625, report.jer ?: error("missing JER"), 0.0)
    }

    @Test fun `an empty explicit UEM does not fall back to guessed recording extent`() {
        val report = score(listOf(Turn("A", 0, 5)), listOf(Turn(null, 8, 9)), emptyList())
        assertEquals(0L, report.scoredSamples)
        assertEquals(0L, report.referenceSpeakerSamples)
        assertEquals(0L, report.unknownSpeakerSamples)
        assertEquals(Counts(0, 0, 0), report.vad)
        assertNull(report.der)
        assertNull(report.jer)
    }

    @Test fun `a single sample above Double integer precision can decide DER mapping`() {
        val wide = 1L shl 53
        val report = score(
            reference = listOf(Turn("A", 0, 2 * wide), Turn("B", 2 * wide, 4 * wide + 1)),
            predicted = listOf(
                Turn("x", 0, wide), Turn("y", wide, 2 * wide),
                Turn("x", 2 * wide, 3 * wide + 1), Turn("y", 3 * wide + 1, 4 * wide + 1)
            ),
            uem = listOf(Span(0, 4 * wide + 1))
        )
        assertEquals(mapOf("x" to "B", "y" to "A"), report.speakerMapping)
        assertEquals(4 * wide + 1, report.referenceSpeakerSamples)
        assertEquals(2 * wide, report.confusedSpeakerSamples)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `empty UEM span is invalid`() {
        score(emptyList(), emptyList(), listOf(Span(2, 2)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `reference speech must have an identity`() {
        score(listOf(Turn(null, 0, 1)), emptyList(), listOf(Span(0, 1)))
    }
}
