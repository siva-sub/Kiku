package com.kiku.app.models.runtime

import com.kiku.pipeline.audio.Mixdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.PI
import kotlin.math.sin

/** The optional speech fixture reader is canonical PCM only; a silent or malformed file is never accepted. */
class PcmWavTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `a canonical 16 kHz mono wav preserves samples`() {
        val samples = ShortArray(1_600) { index ->
            (sin(2.0 * PI * 440.0 * index / 16_000.0) * 8_000).toInt().toShort()
        }
        val file = temporary.newFile("fixture.wav")
        Mixdown.writeWav(file, samples, channels = 1, sampleRateHz = 16_000)

        val audio = PcmWav.read(file)

        assertEquals(16_000, audio.sampleRateHz)
        assertEquals(samples.size, audio.samples.size)
        assertEquals(samples[100] / 32768f, audio.samples[100], 1e-4f)
    }

    @Test
    fun `reading is bounded by max samples`() {
        val samples = ShortArray(4_000) { 1_000 }
        val file = temporary.newFile("fixture.wav")
        Mixdown.writeWav(file, samples, channels = 1, sampleRateHz = 16_000)

        val audio = PcmWav.read(file, maxSamples = 100)

        assertEquals(100, audio.samples.size)
    }

    @Test
    fun `a non mono wav is rejected`() {
        val file = temporary.newFile("stereo.wav")
        Mixdown.writeWav(file, ShortArray(100), channels = 2, sampleRateHz = 16_000)
        assertTrue(runCatching { PcmWav.read(file) }.isFailure)
    }

    @Test
    fun `an empty wav is rejected`() {
        val file = temporary.newFile("empty.wav")
        Mixdown.writeWav(file, ShortArray(0), channels = 1, sampleRateHz = 16_000)
        assertTrue(runCatching { PcmWav.read(file) }.isFailure)
    }
}
