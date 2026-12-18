package com.kiku.pipeline.diarize

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The WeSpeaker input contract: Kaldi-style 80-bin fbank frames at 16 kHz, never a guessed tensor layout. */
class KaldiFbankTest {

    private fun tone(millis: Int, hz: Double = 440.0): FloatArray {
        val count = KaldiFbank.SAMPLE_RATE * millis / 1_000
        return FloatArray(count) { i -> (0.5 * sin(2.0 * PI * hz * i / KaldiFbank.SAMPLE_RATE)).toFloat() }
    }

    @Test
    fun `a one-second tone produces the expected frame count and feature width`() {
        val features = KaldiFbank.compute(tone(1_000))
        assertEquals(98, features.size)
        assertTrue(features.all { it.size == KaldiFbank.MEL_BINS })
    }

    @Test
    fun `short audio has no frames rather than a zero-padded one`() {
        assertEquals(0, KaldiFbank.frameCount(KaldiFbank.FRAME_LENGTH - 1))
        assertEquals(0, KaldiFbank.compute(FloatArray(KaldiFbank.FRAME_LENGTH - 1)).size)
        assertEquals(1, KaldiFbank.frameCount(KaldiFbank.FRAME_LENGTH))
    }

    @Test
    fun `the WeSpeaker hamming window is supported and finite`() {
        val features = KaldiFbank.compute(tone(500), KaldiFbank.Window.HAMMING)
        assertEquals(48, features.size)
        assertTrue(features.all { it.size == KaldiFbank.MEL_BINS })
        assertTrue(features.flatMap { it.toList() }.all { it.isFinite() })
    }

    @Test
    fun `a real tone produces finite, non-constant log-mel energies`() {
        val features = KaldiFbank.compute(tone(500))
        val values = features.flatMap { it.toList() }
        assertTrue("all values must be finite", values.all { it.isFinite() })
        assertTrue("a tone must not collapse to one value across bins", values.distinct().size > 1)
        assertTrue("the tone must carry energy somewhere", values.any { it > -30f })
    }
}
