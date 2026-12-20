package com.kiku.ml.speech

import com.kiku.pipeline.asr.SpeechActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlapDetectorTest {
    private fun soloScores(vararg runs: Pair<Int, Int>): FloatArray {
        val labels = runs.flatMap { (speaker, frames) -> List(frames) { speaker } }
        return FloatArray(labels.size * 7) { if (it % 7 == labels[it / 7]) -0.1f else -8f }
    }

    @Test
    fun `a single confident speaker switch cuts at the boundary or middle of a short pause`() {
        val direct = soloScores(1 to 90, 2 to 90)
        assertEquals(SpeechActivity.Handoff(90 * 270), OverlapDetector.activity(direct))
        assertFalse(OverlapDetector.detected(direct))
        val paused = soloScores(0 to 7, 3 to 60, 0 to 5, 1 to 80, 0 to 3)
        assertEquals(SpeechActivity.Handoff((67 + 72) * 270 / 2), OverlapDetector.activity(paused))
    }

    @Test
    fun `weak short returning or third speakers cannot authorize a clean cut`() {
        val weak = soloScores(1 to 90, 2 to 90)
        for (frame in 90 until 105) weak[frame * 7 + 2] = -0.4f
        for (scores in listOf(
            weak,
            soloScores(1 to 90, 2 to 47),
            soloScores(1 to 47, 2 to 90),
            soloScores(1 to 90, 0 to 4, 1 to 90),
            soloScores(1 to 90, 2 to 90, 1 to 90),
            soloScores(1 to 90, 2 to 90, 3 to 1),
            soloScores(1 to 90, 4 to 3, 2 to 90),
            soloScores(1 to 90, 0 to 31, 2 to 90)
        )) assertEquals(SpeechActivity.Single, OverlapDetector.activity(scores))
    }

    @Test
    fun `a wider pause needs two staggered confident windows on each side`() {
        for (gap in listOf(15, 30)) {
            val clear = soloScores(3 to 72, 0 to gap, 1 to 72)
            val cut = SpeechActivity.Handoff((144 + gap) * 270 / 2)
            assertEquals(cut, OverlapDetector.activity(clear) { error("already supported") })
            for (frames in listOf(0..8, (135 + gap) until (144 + gap))) {
                val weak = clear.copyOf()
                for (frame in frames) weak[frame * 7 + if (frame < 72) 3 else 1] = -0.4f
                assertEquals(SpeechActivity.Single, OverlapDetector.activity(weak))
            }
        }
        assertEquals(SpeechActivity.Single, OverlapDetector.activity(soloScores(1 to 71, 0 to 15, 2 to 90)))
        assertEquals(SpeechActivity.Single, OverlapDetector.activity(soloScores(1 to 90, 0 to 15, 2 to 71)))
    }

    private fun possiblePair(frames: Int, pair: Int, size: Int = 120): FloatArray {
        val scores = soloScores(1 to size)
        for (frame in 15 until 15 + frames) {
            scores[frame * 7 + 1] = -0.35f
            scores[frame * 7 + pair] = -1.3f
        }
        return scores
    }

    @Test
    fun `sustained secondary evidence permits one retry but only aligned real overlap counts`() {
        for (pair in 4..6) {
            val soft = possiblePair(30, pair)
            assertEquals(SpeechActivity.Single, OverlapDetector.activity(soft))
            var attempts = 0
            val result = OverlapDetector.activity(soft) {
                attempts++
                soloScores(0 to 45, 4 to 30, 1 to 105)
            }
            assertEquals(SpeechActivity.Simultaneous, result)
            assertEquals(1, attempts)
            for (retry in listOf(
                soloScores(1 to 180),
                soloScores(4 to 44, 1 to 136),
                soloScores(1 to 45, 6 to 29, 1 to 106),
                soloScores(1 to 80, 6 to 40, 1 to 60)
            )) assertEquals(SpeechActivity.Single, OverlapDetector.activity(soft) { retry })
        }
    }

    @Test
    fun `brief or long-span soft evidence never schedules a retry`() {
        val interrupted = possiblePair(59, 4).apply { this[(15 + 29) * 7 + 4] = -1.7f }
        for (scores in listOf(possiblePair(29, 4), interrupted, possiblePair(30, 5, 235))) {
            assertEquals(SpeechActivity.Single, OverlapDetector.activity(scores) { error("unnecessary retry") })
        }
    }

    @Test
    fun `weak pair evidence does not displace a supported handoff or trigger two retries`() {
        val switched = possiblePair(30, 4, 90) + soloScores(2 to 90)
        val handoff = OverlapDetector.activity(switched) { error("clean switch") }
        assertEquals(SpeechActivity.Handoff(90 * 270), handoff)
        val marginal = possiblePair(30, 4) + soloScores(6 to 12)
        var attempts = 0
        val decision = OverlapDetector.activity(marginal) {
            attempts++
            soloScores(1 to 192)
        }
        assertEquals(SpeechActivity.Single, decision)
        assertEquals(1, attempts)
    }

    @Test
    fun `a clean switch cannot mask confirmed overlap or a successful rescan`() {
        val near = soloScores(2 to 90, 1 to 90, 4 to 14)
        val confirmed = soloScores(2 to 90, 1 to 90, 4 to 30, 1 to 30)
        assertEquals(SpeechActivity.Simultaneous, OverlapDetector.activity(confirmed))
        assertEquals(SpeechActivity.Simultaneous, OverlapDetector.activity(near) { confirmed })
    }

    @Test
    fun `one marginal run permits a guarded rescan not a relaxed threshold or padded speaker`() {
        fun scores(n: Int, pre: Int = 45) = FloatArray((pre + n + 45) * 7) {
            val pair = it / 7 in pre until pre + n
            if (it % 7 == (if (pair) 4 else 1)) -0.1f else -8f
        }
        assertEquals(SpeechActivity.Single, OverlapDetector.activity(scores(14)))
        assertEquals(SpeechActivity.Single, OverlapDetector.activity(scores(11)) { error("no near miss") })
        assertEquals(SpeechActivity.Simultaneous, OverlapDetector.activity(scores(15)) { error("already confirmed") })
        assertEquals(SpeechActivity.Single, OverlapDetector.activity(scores(12)) { scores(29) })
        assertEquals(SpeechActivity.Single, OverlapDetector.activity(scores(14)) { scores(48, 0) })
        assertEquals(SpeechActivity.Simultaneous, OverlapDetector.activity(scores(14)) { scores(30) })
    }

    @Test
    fun `a short uncertain bridge between two stable distinct speakers is a handoff`() {
        fun decision(frames: Int, after: Int): SpeechActivity {
            val labels = IntArray(90) { 2 } + IntArray(frames) { 6 } + IntArray(90) { after }
            val scores = FloatArray(labels.size * 7) { if (it % 7 == labels[it / 7]) -0.4f else -4f }
            return OverlapDetector.activity(scores)
        }
        assertEquals(SpeechActivity.Handoff(100 * 270), decision(20, 3))
        assertEquals(SpeechActivity.Simultaneous, decision(20, 2))
        assertEquals(SpeechActivity.Simultaneous, decision(40, 3))
    }

    @Test
    fun `requires contiguous overlap and counts each speaker pair`() {
        fun frames(vararg classes: Int) = FloatArray(classes.size * 7) {
            if (it % 7 == classes[it / 7]) -0.1f else -8f
        }
        assertTrue(OverlapDetector.detected(frames(*IntArray(15) { 4 + it % 3 })))
        assertFalse(OverlapDetector.detected(frames(*IntArray(29) { if (it == 14) 1 else 5 })))
        assertFalse(OverlapDetector.detected(frames(*IntArray(32) { it % 4 })))
    }
}
