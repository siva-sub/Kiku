package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnAttributionTest {

    private fun sentence(start: Long, end: Long): TranscriptSentence =
        TranscriptSentence(0, listOf(TimedWord("test", start, end)), start, end)

    @Test
    fun `the turn with the most overlap wins`() {
        val turns = listOf(
            DiarizationTurn(0, 0, 2_000),
            DiarizationTurn(1, 2_000, 10_000)
        )
        val result = TurnAttribution.attribute(listOf(sentence(1_000, 4_000)), turns)
        assertEquals(1, result.size)
        assertEquals(1, result[0].speaker)
    }

    @Test
    fun `a sentence barely touched by a turn stays unlabelled`() {
        val turns = listOf(DiarizationTurn(2, 0, 500))
        val result = TurnAttribution.attribute(listOf(sentence(0, 10_000)), turns)
        assertNull(result[0].speaker)
        assertTrue(result[0].overlapping.isEmpty())
    }

    @Test
    fun `overlapping speech keeps the primary and reports the other`() {
        val turns = listOf(
            DiarizationTurn(0, 0, 6_000),
            DiarizationTurn(1, 3_000, 9_000)
        )
        val result = TurnAttribution.attribute(listOf(sentence(3_000, 6_000)), turns)
        assertEquals(0, result[0].speaker)
        assertEquals(listOf(1), result[0].overlapping)
    }

    @Test
    fun `a tie goes to the speaker whose turn started first`() {
        val turns = listOf(
            DiarizationTurn(5, 0, 4_000),
            DiarizationTurn(4, 0, 4_000)
        )
        val result = TurnAttribution.attribute(listOf(sentence(1_000, 3_000)), turns)
        assertEquals(5, result[0].speaker)
    }

    @Test
    fun `no turns means no label, never an invented one`() {
        val result = TurnAttribution.attribute(listOf(sentence(0, 1_000)), emptyList())
        assertNull(result[0].speaker)
        assertEquals(0.0, result[0].coverage, 0.0)
    }

    @Test
    fun `coverage never exceeds one when turns overlap`() {
        val turns = listOf(
            DiarizationTurn(0, 0, 2_000),
            DiarizationTurn(1, 0, 2_000)
        )
        val result = TurnAttribution.attribute(listOf(sentence(1_000, 2_000)), turns)
        assertTrue(result[0].coverage <= 1.0)
    }
}
