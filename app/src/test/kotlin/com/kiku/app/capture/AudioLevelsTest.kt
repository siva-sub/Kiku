package com.kiku.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The level meter and the `KikuCapture: rms=` marker are the only evidence a reader has that a stream is
 * alive. A meter that reports a constant is worse than no meter, so the maths is checked against a tone.
 */
class AudioLevelsTest {

    @Test fun `quiet but active streams are visible without changing the recorded signal`() {
        val peak = AudioLevels.peak(shortArrayOf(0, -33, 22))
        assertTrue(peak < .002f) // Less than one pixel on a linear 300 px meter.
        assertTrue(AudioLevels.meter(peak) in 0.15f..0.19f)
        assertTrue(AudioLevels.meter(.01f) > AudioLevels.meter(peak))
        assertEquals(1f, AudioLevels.meter(1f), 0f)
        assertEquals(0f, AudioLevels.meter(0f), 0f)
        assertEquals(0f, AudioLevels.meter(Float.NaN), 0f)
    }

    private fun tone(samples: Int, amplitude: Int = Short.MAX_VALUE.toInt()): ShortArray =
        ShortArray(samples) { i -> (amplitude * sin(2 * PI * 440.0 * i / 16_000.0)).toInt().toShort() }

    @Test
    fun `a full-scale square has about zero decibels and a sine about minus three`() {
        val square = ShortArray(1_000) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        assertEquals(0.0, AudioLevels.rmsDb(square), 0.1)
        // RMS of a full-scale sine is 1/sqrt(2): 20*log10(0.7071) = -3.01 dB.
        assertEquals(-3.0, AudioLevels.rmsDb(tone(1_000)), 0.2)
    }

    @Test
    fun `silence is negative infinity, not a made-up floor`() {
        assertEquals(Double.NEGATIVE_INFINITY, AudioLevels.rmsDb(ShortArray(320)), 0.0)
        assertEquals(0f, AudioLevels.peak(ShortArray(320)), 0.0f)
    }

    @Test
    fun `peak is the absolute maximum over the requested window`() {
        val samples = ShortArray(10) { 0 }.also { it[3] = (-20_000).toShort(); it[8] = 1_000 }
        assertEquals(20_000f / Short.MAX_VALUE, AudioLevels.peak(samples), 0.0001f)
        assertEquals(1_000f / Short.MAX_VALUE, AudioLevels.peak(samples, from = 5), 0.0001f)
        assertTrue(AudioLevels.peak(samples, from = 9, until = 9) == 0f)
    }

    @Test
    fun `float conversion keeps full-scale negative at minus one and positive at one`() {
        val floats = AudioLevels.toFloat(shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE))
        assertEquals(-1.0f, floats[0], 0.0001f)
        assertEquals(0.0f, floats[1], 0.0f)
        assertEquals(1.0f, floats[2], 0.0001f)
    }
}
