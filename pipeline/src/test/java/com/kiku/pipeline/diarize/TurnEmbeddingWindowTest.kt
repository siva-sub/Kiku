package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * One long speaker turn must be embedded from a bounded window, not by reading the entire turn. The pinned
 * WeSpeaker LiteRT graph declares a fixed 298-frame (about 3 s) input and crops longer features anyway.
 */
class TurnEmbeddingWindowTest {

    @Test
    fun `a long turn is embedded from only its first three seconds`() {
        assertEquals(0L until 48_000L, TurnEmbeddingWindow.forTurn(0, 80_000))
        assertEquals(16_000L until 64_000L, TurnEmbeddingWindow.forTurn(16_000, 96_000))
    }

    @Test
    fun `a short turn keeps all of its samples`() {
        assertEquals(10_000L until 42_000L, TurnEmbeddingWindow.forTurn(10_000, 42_000))
    }

    @Test
    fun `a turn shorter than one fbank frame is not embedded`() {
        assertNull(TurnEmbeddingWindow.forTurn(100, 499))
    }
}
