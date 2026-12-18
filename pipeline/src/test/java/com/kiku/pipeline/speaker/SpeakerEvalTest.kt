package com.kiku.pipeline.speaker

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerEvalTest {

    @Test
    fun `perfect naming is precision and recall one`() {
        val report = SpeakerEval.evaluate(mapOf("u1" to "ana", "u2" to "ben"), mapOf("u1" to "ana", "u2" to "ben"))
        assertEquals(1.0, report.precision, 1e-9)
        assertEquals(1.0, report.recall, 1e-9)
        assertEquals(1.0, report.f1, 1e-9)
    }

    @Test
    fun `leaving a turn unnamed is a false negative, not a false positive`() {
        val report = SpeakerEval.evaluate(mapOf("u1" to "ana", "u2" to "ben"), mapOf("u1" to "ana"))
        assertEquals(1.0, report.precision, 1e-9)
        assertEquals(0.5, report.recall, 1e-9)
        assertEquals(1, report.falseNegatives)
        assertEquals(0, report.falsePositives)
    }

    @Test
    fun `a wrong name costs both sides`() {
        val report = SpeakerEval.evaluate(mapOf("u1" to "ana"), mapOf("u1" to "ben"))
        assertEquals(0.0, report.precision, 1e-9)
        assertEquals(0.0, report.recall, 1e-9)
        assertEquals(1, report.falsePositives)
        assertEquals(1, report.falseNegatives)
    }

    @Test
    fun `an invented turn is a false positive`() {
        val report = SpeakerEval.evaluate(emptyMap(), mapOf("u9" to "ana"))
        assertEquals(0.0, report.precision, 1e-9)
        assertEquals(1, report.falsePositives)
    }

    @Test
    fun `empty input does not divide by zero`() {
        val report = SpeakerEval.evaluate(emptyMap(), emptyMap())
        assertEquals(0.0, report.precision, 1e-9)
        assertEquals(0.0, report.recall, 1e-9)
        assertEquals(0.0, report.f1, 1e-9)
    }
}
