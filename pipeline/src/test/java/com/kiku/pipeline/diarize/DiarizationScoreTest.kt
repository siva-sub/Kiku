package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiarizationScoreTest {

    private fun turn(speaker: String, startMs: Long, endMs: Long) = DiarizationScore.Turn(speaker, startMs, endMs)

    @Test
    fun `identical turns score zero`() {
        val turns = listOf(turn("a", 0, 1_000), turn("b", 1_000, 2_000))
        val report = DiarizationScore.score(turns, turns)
        assertEquals(0.0, report.der, 1e-9)
        assertEquals(mapOf("a" to "a", "b" to "b"), report.mapping)
    }

    @Test
    fun `a missing half is a miss, not confusion`() {
        val reference = listOf(turn("a", 0, 1_000), turn("a", 1_000, 2_000))
        val predicted = listOf(turn("x", 0, 1_000))
        val report = DiarizationScore.score(reference, predicted)
        assertEquals(0.5, report.der, 1e-9)
        assertEquals(0.5, report.missRate, 1e-9)
        assertEquals(0.0, report.confusionRate, 1e-9)
    }

    @Test
    fun `extra speech is a false alarm`() {
        val reference = listOf(turn("a", 0, 1_000))
        val predicted = listOf(turn("x", 0, 1_000), turn("x", 1_000, 2_000))
        val report = DiarizationScore.score(reference, predicted)
        assertEquals(0.5, report.der, 1e-9)
        assertEquals(0.5, report.falseAlarmRate, 1e-9)
    }

    @Test
    fun `a swapped speaker is confusion`() {
        val reference = listOf(turn("a", 0, 1_000), turn("b", 1_000, 2_000))
        val predicted = listOf(turn("x", 0, 1_000), turn("y", 1_000, 2_000))
        // Greedy maps x->a and y->b, so a different mapping would be confusion; this one is perfect.
        assertEquals(0.0, DiarizationScore.score(reference, predicted).der, 1e-9)
        val crossed = listOf(turn("x", 0, 1_000), turn("x", 1_000, 2_000))
        assertTrue(DiarizationScore.score(reference, crossed).confusionRate > 0.0)
    }

    @Test
    fun `empty input is zero rather than a division by zero`() {
        val report = DiarizationScore.score(emptyList(), emptyList())
        assertEquals(0.0, report.der, 1e-9)
        assertEquals(0, report.frames)
    }
}
