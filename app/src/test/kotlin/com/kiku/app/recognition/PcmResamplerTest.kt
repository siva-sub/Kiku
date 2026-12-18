package com.kiku.app.recognition

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** External recogniser input arrives at the caller's rate and channel count; the ASR port only accepts 16 kHz mono. */
class PcmResamplerTest {

    private fun tone(frames: Int, rate: Int, amplitude: Int = 20_000): ShortArray =
        ShortArray(frames) { i -> (amplitude * sin(2 * PI * 440.0 * i / rate)).toInt().toShort() }

    @Test
    fun `sixteen kilohertz mono is passed through unchanged`() {
        val input = tone(320, 16_000)
        assertArrayEquals(input, PcmResampler.toMono16k(input, channels = 1, sampleRate = 16_000))
    }

    @Test
    fun `eight kilohertz doubles the frame count and keeps the signal non-silent`() {
        val output = PcmResampler.toMono16k(tone(1_000, 8_000), channels = 1, sampleRate = 8_000)
        assertEquals(2_000, output.size)
        assertTrue(output.any { it.toInt() != 0 })
    }

    @Test
    fun `forty eight kilohertz becomes one third of the frames`() {
        val output = PcmResampler.toMono16k(tone(48_000, 48_000), channels = 1, sampleRate = 48_000)
        assertEquals(16_000, output.size)
        assertTrue(output.any { it.toInt() != 0 })
    }

    @Test
    fun `stereo is downmixed by averaging both channels`() {
        val interleaved = shortArrayOf(1_000, 3_000, -2_000, -4_000)
        assertArrayEquals(
            shortArrayOf(2_000, -3_000),
            PcmResampler.toMono16k(interleaved, channels = 2, sampleRate = 16_000)
        )
    }

    @Test
    fun `a short or empty buffer does not fabricate audio`() {
        assertEquals(0, PcmResampler.toMono16k(ShortArray(0), 1, 16_000).size)
        assertEquals(0, PcmResampler.toMono16k(ShortArray(0), 2, 48_000).size)
    }
}
