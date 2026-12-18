package com.kiku.pipeline.audio

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class PcmResamplerTest {
    private fun tone(hz: Int, rate: Int, count: Int): ShortArray = ShortArray(count) {
        (sin(2 * PI * hz * it / rate) * 20_000).toInt().toShort()
    }
    private fun rms(samples: ShortArray): Double = sqrt(samples.map { it.toDouble() * it }.average())

    @Test fun `chunk boundaries do not alter resampled speech-band waveform`() {
        val input = tone(1_000, 48_000, 48_000)
        val whole = PcmResampler(48_000).let { it.accept(input) + it.finish() }
        val streamed = PcmResampler(48_000)
        val chunks = input.toList().chunked(1_117).flatMap { streamed.accept(it.toShortArray()).toList() }
            .toShortArray() + streamed.finish()
        assertArrayEquals(whole, chunks)
        assertEquals(16_000, whole.size)
        assertTrue(rms(whole) > 13_000)
    }

    @Test fun `out of band input is attenuated before downsampling not aliased into speech`() {
        val filter = PcmResampler(48_000)
        val result = filter.accept(tone(12_000, 48_000, 48_000)) + filter.finish()
        assertTrue("aliased RMS was ${rms(result)}", rms(result.copyOfRange(32, result.size - 32)) < 400)
    }

    @Test fun `native sixteen kilohertz input remains exactly unchanged`() {
        val input = tone(450, 16_000, 3_319)
        val resampler = PcmResampler(16_000)
        assertArrayEquals(input, resampler.accept(input) + resampler.finish())
    }
}
