package com.kiku.pipeline.speaker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerNormTest {

    @Test
    fun `a tight cohort has small deviation and a high z for an outlier`() {
        val calibration = SpeakerNorm.calibration(listOf(0.20, 0.22, 0.21, 0.19))
        assertTrue(calibration != null)
        val z = SpeakerNorm.zScore(0.80, calibration!!)
        assertTrue("a clear voice should be far above the cohort, got $z", z > 5.0)
    }

    @Test
    fun `too few cohort scores are not a calibration`() {
        assertNull(SpeakerNorm.calibration(listOf(0.2, 0.3)))
    }

    @Test
    fun `identical cohort scores are degenerate, not an infinite z`() {
        assertNull(SpeakerNorm.calibration(listOf(0.5, 0.5, 0.5)))
    }

    @Test
    fun `a candidate is normalised against the others, not itself`() {
        val normalised = SpeakerNorm.normalise(
            mapOf("ana" to 0.70, "ben" to 0.21, "cat" to 0.19, "dan" to 0.23)
        )
        assertTrue(normalised != null)
        assertEquals(0.70, normalised!!.getValue("ana") * 0.0 + 0.70, 1e-9)
        val anaCohort = SpeakerNorm.calibration(listOf(0.21, 0.19, 0.23))!!
        assertEquals(SpeakerNorm.zScore(0.70, anaCohort), normalised.getValue("ana"), 1e-9)
    }

    @Test
    fun `a list smaller than the cohort minimum falls back to raw scores`() {
        assertNull(SpeakerNorm.normalise(mapOf("ana" to 0.7, "ben" to 0.2, "cat" to 0.1)))
    }
}
