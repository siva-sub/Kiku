package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSegmenterTest {

    private fun word(text: String, start: Long, end: Long) = TimedWord(text, start, end)

    @Test
    fun `splits after terminal punctuation`() {
        val sentences = SentenceSegmenter.segment(
            listOf(word("Hello.", 0, 400), word("World", 420, 800))
        )
        assertEquals(2, sentences.size)
        assertEquals("Hello.", sentences[0].text)
        assertEquals("World", sentences[1].text)
    }

    @Test
    fun `splits on a pause of the configured gap`() {
        val sentences = SentenceSegmenter.segment(
            listOf(word("first", 0, 500), word("second", 1_400, 1_900))
        )
        assertEquals(2, sentences.size)
    }

    @Test
    fun `does not split on a short gap`() {
        val sentences = SentenceSegmenter.segment(
            listOf(word("first", 0, 500), word("second", 900, 1_400))
        )
        assertEquals(1, sentences.size)
        assertEquals("first second", sentences[0].text)
    }

    @Test
    fun `folds a backchannel into the sentence before it`() {
        val sentence = listOf(
            word("This", 0, 100),
            word("is", 120, 200),
            word("complete.", 220, 900),
            word("Okay", 1_700, 1_900)
        )
        val sentences = SentenceSegmenter.segment(sentence)
        assertEquals(2, sentences.size)
        assertEquals("This is complete.", sentences[0].text)
        assertEquals("Okay", sentences[1].text)
    }

    @Test
    fun `folds a one-word fragment into a sentence that has no terminal punctuation`() {
        val words = listOf(
            word("This", 0, 100), word("is", 120, 200), word("complete", 220, 900),
            word("Okay", 1_700, 1_900),
            word("Let", 2_700, 2_800), word("us", 2_820, 2_900), word("start.", 2_920, 3_400)
        )
        val sentences = SentenceSegmenter.segment(words)
        assertEquals(2, sentences.size)
        assertTrue(sentences[0].text.endsWith("Okay"))
        assertEquals("Let us start.", sentences[1].text)
    }

    @Test
    fun `does not fold a fragment after a terminal punctuation boundary`() {
        val words = listOf(
            word("This", 0, 100), word("is", 120, 200), word("complete.", 220, 900),
            word("Okay", 1_700, 1_900)
        )
        val sentences = SentenceSegmenter.segment(words)
        assertEquals(2, sentences.size)
        assertEquals("This is complete.", sentences[0].text)
        assertEquals("Okay", sentences[1].text)
    }

    @Test
    fun `cuts a long unpunctuated run at the word limit`() {
        val words = (0 until 45).map { index ->
            TimedWord("word$index", index * 100L, index * 100L + 80)
        }
        val sentences = SentenceSegmenter.segment(words)
        assertEquals(2, sentences.size)
        assertEquals(40, sentences[0].wordCount)
        assertEquals(5, sentences[1].wordCount)
    }

    @Test
    fun `an empty transcript has no sentences`() {
        assertTrue(SentenceSegmenter.segment(emptyList()).isEmpty())
        assertTrue(SentenceSegmenter.segment(listOf(TimedWord(" ", 0, 10))).isEmpty())
    }
}
