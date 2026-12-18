package com.kiku.pipeline.asr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiariZenTurnsTest {
    private fun framePlan(vararg counts: Pair<Int, Int>): DiariZenTurns? {
        val ids = counts.flatMap { (n, id) -> List(n) { id } }.toIntArray()
        return DiariZenTurns.from(ids.copyOf(799), ids.size * 320)
    }

    @Test fun `ignore isolated glitches and predictions in padding`() {
        val output = IntArray(799) { if (it in 30..32 || it >= 170) 10 else 3 }
        val plan = requireNotNull(DiariZenTurns.from(output, 160 * 320))
        assertEquals(SpeechActivity.Single, plan.activity)
    }

    @Test fun `consecutive speakers switch on the sample clock without sharing audio`() {
        val plan = requireNotNull(framePlan(101 to 2, 120 to 4))
        assertEquals(SpeechActivity.Handoff(101 * 320), plan.activity)
    }

    @Test fun `two simultaneous voices are not a handoff or a matchable identity`() {
        val plan = requireNotNull(framePlan(108 to 5))
        assertEquals(SpeechActivity.Simultaneous, plan.activity)
        assertNull(plan.primary(FloatArray(108 * 320)))
    }

    @Test fun `unknown and silent observations preserve the previous detector result`() {
        assertNull(DiariZenTurns.from(IntArray(799), 100000))
        assertNull(DiariZenTurns.from(IntArray(798), 100000))
        assertNull(DiariZenTurns.from(IntArray(799) { 16 }, 100000))
        assertNull(DiariZenTurns.from(IntArray(799) { 1 }, 256001))
    }

    @Test fun `interruption preserves the main speech without ever enrolling mixed samples`() {
        val indices = intArrayOf(5, 6, 7, 8, 9, 10)
        val primary = intArrayOf(1, 1, 1, 2, 2, 3)
        for (i in indices.indices) {
            val plan = requireNotNull(framePlan(120 to primary[i], 25 to indices[i], 120 to primary[i]))
            val pcm = FloatArray(265 * 320) { if (it / 320 in 120..144) -1f else .2f }
            val clean = requireNotNull(plan.primary(pcm))
            assertTrue(clean.size in 24000..(240 * 320))
            assertArrayEquals(FloatArray(clean.size) { .2f }, clean, 0f)
        }
    }
}
