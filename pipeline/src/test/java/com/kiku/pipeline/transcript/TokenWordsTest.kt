package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenWordsTest {

    private fun from(tokens: List<String>, times: List<Float>, durations: List<Float>) =
        TokenWords.fromTokens(tokens.toTypedArray(), times.toFloatArray(), durations.toFloatArray())

    @Test
    fun `joins a sentencepiece word split across tokens`() {
        val words = from(
            listOf("\u2581Hel", "lo", "\u2581world"),
            listOf(0.0f, 0.2f, 0.5f),
            listOf(0.2f, 0.3f, 0.4f)
        )
        assertEquals(2, words.size)
        assertEquals("Hello", words[0].text)
        assertEquals(0, words[0].startMs)
        assertEquals(500, words[0].endMs)
        assertEquals("world", words[1].text)
        assertEquals(500, words[1].startMs)
        assertEquals(900, words[1].endMs)
    }

    @Test
    fun `sherpa ASCII space starts a word without altering continuation clocks`() {
        val words = from(
            listOf(" Hel", "lo", ",", " உலக", "ம்", " friend"),
            listOf(0.08f, 0.16f, 0.24f, 0.32f, 0.4f, 0.56f),
            listOf(0.08f, 0.08f, 0f, 0.08f, 0.08f, 0.16f)
        )
        assertEquals(listOf(TimedWord("Hello,", 80, 240), TimedWord("உலகம்", 320, 480),
            TimedWord("friend", 560, 720)), words)
    }

    @Test
    fun `standalone ASCII space supplies only a boundary and never timing`() {
        val words = from(
            listOf(" one", " ", "", "two", "\u2581three"),
            listOf(0.08f, Float.NaN, Float.NaN, 0.32f, 0.56f),
            listOf(0.08f, Float.NaN, Float.NaN, 0.08f, 0.08f)
        )
        assertEquals(listOf(TimedWord("one", 80, 160), TimedWord("two", 320, 400),
            TimedWord("three", 560, 640)), words)
    }

    @Test
    fun `a token without the marker continues the current word`() {
        val words = from(
            listOf("\u2581meet", "ing"),
            listOf(1.0f, 1.3f),
            listOf(0.3f, 0.2f)
        )
        assertEquals(1, words.size)
        assertEquals("meeting", words[0].text)
        assertEquals(1_000, words[0].startMs)
        assertEquals(1_500, words[0].endMs)
    }

    @Test
    fun `a stray continuation before any word starts a word rather than being dropped`() {
        val words = from(listOf("ing", "\u2581next"), listOf(0.0f, 0.4f), listOf(0.4f, 0.2f))
        assertEquals(2, words.size)
        assertEquals("ing", words[0].text)
        assertEquals("next", words[1].text)
    }

    @Test
    fun `mismatched arrays produce nothing rather than a guess`() {
        assertTrue(TokenWords.fromTokens(arrayOf("\u2581a"), floatArrayOf(), floatArrayOf()).isEmpty())
        assertTrue(TokenWords.fromTokens(emptyArray(), floatArrayOf(0f), floatArrayOf(0f)).isEmpty())
    }

    @Test
    fun `empty tokens are skipped and times stay monotonic`() {
        val words = from(
            listOf("\u2581one", "", "\u2581two"),
            listOf(0.0f, 0.5f, 1.0f),
            listOf(0.5f, 0.0f, 0.5f)
        )
        assertEquals(listOf("one", "two"), words.map { it.text })
        assertTrue(words.zipWithNext().all { (first, second) -> second.startMs >= first.startMs })
    }

    @Test
    fun `a mismatch in either timing array preserves words but invalidates every clock`() {
        val tokens = arrayOf("\u2581Hel", "", "\u2581", "lo", ",", "\u2581world")
        val complete = FloatArray(tokens.size) { 0.2f }
        val expected = listOf(WordClockObservation("Hello,", null), WordClockObservation("world", null))

        for (wrongSize in listOf(0, tokens.size - 1, tokens.size + 1)) {
            val mismatched = FloatArray(wrongSize) { 0.2f }
            assertEquals(expected, TokenWords.observeTokens(tokens, mismatched, complete))
            assertEquals(expected, TokenWords.observeTokens(tokens, complete, mismatched))
            assertTrue(TokenWords.fromTokens(tokens, complete, mismatched).isEmpty())
        }
    }

    @Test
    fun `invalid starts or durations preserve a word at its original ordinal`() {
        val tokens = arrayOf("\u2581before", "\u2581mid", "dle", "\u2581after")
        val times = floatArrayOf(0f, 1f, 1.5f, 2f)
        val durations = floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f)
        val expected = listOf(
            WordClockObservation("before", TimedWord("before", 0, 500)),
            WordClockObservation("middle", null),
            WordClockObservation("after", TimedWord("after", 2_000, 2_500))
        )
        val invalidValues = listOf(
            -0.0001f, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.MAX_VALUE
        )

        for (invalid in invalidValues) {
            val badTimes = times.copyOf().also { it[2] = invalid }
            val badDurations = durations.copyOf().also { it[2] = invalid }
            assertEquals("start $invalid", expected, TokenWords.observeTokens(tokens, badTimes, durations))
            assertEquals("duration $invalid", expected, TokenWords.observeTokens(tokens, times, badDurations))
            assertTrue(TokenWords.fromTokens(tokens, times, badDurations).isEmpty())
        }
    }

    @Test
    fun `end overflow does not clamp or wrap a word clock`() {
        val observations = TokenWords.observeTokens(
            arrayOf("\u2581overflow", "\u2581next"),
            floatArrayOf(6e15f, 1f),
            floatArrayOf(6e15f, 0.5f)
        )
        assertEquals(
            listOf(
                WordClockObservation("overflow", null),
                WordClockObservation("next", TimedWord("next", 1_000, 1_500))
            ),
            observations
        )
    }

    @Test
    fun `backwards continuation starts invalidate only their word even in the same rounded millisecond`() {
        val observations = TokenWords.observeTokens(
            arrayOf("\u2581back", "ward", "s", "\u2581next"),
            floatArrayOf(1f, 1.0004f, 1.0003f, 0.5f),
            floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f)
        )
        assertEquals(
            listOf(
                WordClockObservation("backwards", null),
                WordClockObservation("next", TimedWord("next", 500, 1_000))
            ),
            observations
        )
    }

    @Test
    fun `clock endpoints use separately rounded starts and durations and keep the maximum end`() {
        val observations = TokenWords.observeTokens(
            arrayOf("\u2581round", "\u2581over", "lap"),
            floatArrayOf(0.0006f, 0.1f, 0.3f),
            floatArrayOf(0.0006f, 0.5f, 0.1f)
        )
        val expected = listOf(TimedWord("round", 1, 2), TimedWord("overlap", 100, 600))
        assertEquals(expected.map { WordClockObservation(it.text, it) }, observations)
    }

    @Test
    fun `zero durations can contribute points but a rounded zero length word has no clock`() {
        val observations = TokenWords.observeTokens(
            arrayOf("\u2581point", "\u2581two", "-points", "\u2581sub-ms", "\u2581taint", "ed"),
            floatArrayOf(0f, 1f, 1.2f, 2f, 3f, 3.2f),
            floatArrayOf(0f, 0f, 0f, 0.0004f, 0.1f, Float.NaN)
        )
        assertEquals(
            listOf(
                WordClockObservation("point", null),
                WordClockObservation("two-points", TimedWord("two-points", 1_000, 1_200)),
                WordClockObservation("sub-ms", null),
                WordClockObservation("tainted", null)
            ),
            observations
        )
    }
}
