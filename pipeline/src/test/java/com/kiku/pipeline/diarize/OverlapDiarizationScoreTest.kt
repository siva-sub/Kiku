package com.kiku.pipeline.diarize

import com.kiku.pipeline.diarize.OverlapDiarizationScore.Counts
import com.kiku.pipeline.diarize.OverlapDiarizationScore.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverlapDiarizationScoreTest {
    @Test fun `retains simultaneous reference speaker time and overlap miss`() {
        val ref = listOf(Turn("A", 0, 60), Turn("B", 40, 100))
        val pred = listOf(Turn("cluster2", 0, 50), Turn("cluster1", 50, 100))
        val report = OverlapDiarizationScore.score(ref, pred, 100, 10)
        assertEquals(120L, report.referenceSpeakerSamples)
        assertEquals(20L, report.missedSpeakerSamples)
        assertEquals(0L, report.confusedSpeakerSamples)
        assertEquals(1.0 / 6, report.der!!, 1e-10)
        assertEquals(1.0 / 6, report.jer!!, 1e-10)
        assertEquals(Counts(100, 0, 0), report.vad)
        assertEquals(Counts(0, 20, 0), report.overlap)
        assertEquals(Counts(1, 1, 0), report.withinSpeechBoundaries)
        val dry = OverlapDiarizationScore.score(ref, pred, 100, 10, includeOverlap = false)
        assertEquals(80L, dry.referenceSpeakerSamples)
        assertEquals(80L, dry.scoredSamples)
        assertEquals(0.0, dry.der!!, 0.0)
    }

    @Test fun `unknown speech contributes to VAD and DER without claiming identity`() {
        val score = OverlapDiarizationScore.score(listOf(Turn("A", 10, 90)), listOf(Turn(null, 5, 80)), 100, 0)
        assertEquals(Counts(70, 10, 5), score.vad)
        assertEquals(70L, score.confusedSpeakerSamples)
        assertEquals(10L, score.missedSpeakerSamples)
        assertEquals(5L, score.falseSpeakerSamples)
        assertEquals(emptyMap<String, String>(), score.speakerMapping)
        assertEquals(1.0, score.jer!!, 0.0)
        assertEquals(85.0 / 80.0, score.der!!, 1e-10)
    }

    @Test fun `perfect matching is invariant to order and IDs even in overlap`() {
        val ref = listOf(Turn("a", 10, 30), Turn("b", 15, 40), Turn("b", 40, 60))
        val pred = listOf(Turn("r", 15, 60), Turn("g", 10, 30))
        val score = OverlapDiarizationScore.score(ref.reversed(), pred, 80, 0)
        assertEquals(mapOf("g" to "a", "r" to "b"), score.speakerMapping)
        assertEquals(0.0, score.der!!, 0.0)
        assertEquals(0.0, score.jer!!, 0.0)
        assertEquals(Counts(15, 0, 0), score.overlap)
        assertEquals(Counts(2, 0, 0), score.withinSpeechBoundaries)
    }

    @Test fun `global assignment outperforms choosing biggest pair first`() {
        val r = listOf(Turn("A", 0, 16), Turn("B", 16, 23))
        val p = listOf(Turn("x", 0, 9), Turn("y", 9, 16), Turn("x", 16, 23))
        val score = OverlapDiarizationScore.score(r, p, 23, 0)
        assertEquals(mapOf("y" to "A", "x" to "B"), score.speakerMapping)
        assertEquals(9L, score.confusedSpeakerSamples)
    }

    @Test fun `all silent reference leaves DER undefined but measures false speech`() {
        val score = OverlapDiarizationScore.score(emptyList(), listOf(Turn("b", 1, 12)), 20, 0)
        assertNull(score.der)
        assertNull(score.jer)
        assertEquals(11L, score.falseSpeakerSamples)
        assertEquals(Counts(0, 0, 11), score.vad)
        assertNull(score.vad.recall)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `out of range ends are invalid and not cropped silently`() {
        OverlapDiarizationScore.score(listOf(Turn("a", 50, 101)), emptyList(), 100, 0)
    }
}
