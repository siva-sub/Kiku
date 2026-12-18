package com.kiku.ml.speech

import com.kiku.pipeline.asr.SpeechActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlapDetectorTest {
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
