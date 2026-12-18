package com.kiku.pipeline.asr

import org.junit.Assert.assertEquals
import org.junit.Test

/** The decoder context carried across VAD segments is exactly five words, never a stale sentence (ADR-0004). */
class TrailingWordsTest {

    @Test
    fun `takes the trailing five whitespace-separated words`() {
        assertEquals("two three four five six", TrailingWords.last("one two three four five six"))
    }

    @Test
    fun `short text is returned whole`() {
        assertEquals("hello there", TrailingWords.last("hello there"))
    }

    @Test
    fun `extra whitespace does not create empty words`() {
        assertEquals("c d e", TrailingWords.last("  a  b  c\td\ne  ", count = 3))
    }

    @Test
    fun `empty text has no context`() {
        assertEquals("", TrailingWords.last("   "))
    }

    @Test
    fun `a non-positive count asks for no context`() {
        assertEquals("", TrailingWords.last("one two", count = 0))
    }
}
