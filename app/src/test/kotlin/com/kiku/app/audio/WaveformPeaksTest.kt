package com.kiku.app.audio

import android.media.AudioFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WaveformPeaksTest {
    @Test
    fun `seek preroll and end frame are excluded before normalizing both stereo sides`() {
        val peaks = WaveformPeaks(5_000_000, 5_000_500, 2)
        val stereo = pcm16(31, 32767, 0, -500, 500, 100, -50, 0, -1000, 200, 0, -32768, 0, 31)
        stereo.position(2)
        stereo.limit(stereo.limit() - 2)
        peaks.add(stereo, 4_999_875, 8000, 2, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(.5f, 1f), peaks.finish(), .00001f)
    }

    @Test
    fun `a discontinuity keeps its empty bins and each buffer uses its own presentation time`() {
        val peaks = WaveformPeaks(0, 1000, 4)
        peaks.add(pcm16(-32768, 8), 0, 8000, 1, AudioFormat.ENCODING_PCM_16BIT)
        peaks.add(pcm16(-100, -8192), 750, 8000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, .25f), peaks.finish(), .00001f)
    }

    @Test
    fun `fractional microsecond frame periods do not drift across bins`() {
        val peaks = WaveformPeaks(0, 20_000, 2)
        val data = ShortArray(882)
        data[440] = -1000
        data[441] = 500
        peaks.add(pcm16(*data), 0, 44_100, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(1f, .5f), peaks.finish(), .00001f)
    }

    @Test
    fun `clipped float PCM cannot inject infinity or NaN into the waveform`() {
        val peaks = WaveformPeaks(0, 500, 4)
        val data = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        data.putFloat(-.25f).putFloat(Float.NaN).putFloat(Float.POSITIVE_INFINITY).putFloat(2f).flip()
        peaks.add(data, 0, 8000, 1, AudioFormat.ENCODING_PCM_FLOAT)
        assertArrayEquals(floatArrayOf(.25f, 0f, 0f, 1f), peaks.finish(), .00001f)
    }

    @Test
    fun `a real quiet interval differs from an unavailable interval`() {
        val peaks = WaveformPeaks(1000, 1250, 2)
        peaks.add(pcm16(17, -3100), 0, 8000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertNull(peaks.finish())
        peaks.add(pcm16(420, 0, 0, -420), 875, 8000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(0f, 0f), peaks.finish(), 0f)
    }

    @Test
    fun `unsupported encoding or partial frame cannot be interpreted as audio`() {
        val peaks = WaveformPeaks(0, 1000, 1)
        assertThrows(IllegalArgumentException::class.java) {
            peaks.add(pcm16(1, -2), 0, 8000, 1, AudioFormat.ENCODING_INVALID)
        }
        assertThrows(IllegalArgumentException::class.java) {
            peaks.add(pcm16(1, -2, 3), 0, 8000, 2, AudioFormat.ENCODING_PCM_16BIT)
        }
        assertNull(peaks.finish())
    }

    @Test
    fun `WAV bit depths retain polarity and relative peaks`() {
        val samples = mapOf(
            AudioFormat.ENCODING_PCM_8BIT to byteArrayOf(0, -64),
            AudioFormat.ENCODING_PCM_24BIT_PACKED to byteArrayOf(0, 0, -128, 0, 0, 64),
            AudioFormat.ENCODING_PCM_32BIT to byteArrayOf(0, 0, 0, -128, 0, 0, 0, 64)
        )
        for ((encoding, bytes) in samples) {
            val peaks = WaveformPeaks(0, 250, 2)
            peaks.add(ByteBuffer.wrap(bytes), 0, 8000, 1, encoding)
            assertArrayEquals(floatArrayOf(1f, .5f), peaks.finish(), .00001f)
        }
    }

    @Test
    fun `out of bounds windows and bin counts do not even open a recording`() = runBlocking {
        val unopened = object : File("unopened.wav") {
            override fun isFile(): Boolean = throw AssertionError("Unexpected file access")
        }
        assertNull(readWaveform(unopened, -1, 1, 16))
        assertNull(readWaveform(unopened, 20, 20, 16))
        assertNull(readWaveform(unopened, 2, 90_003, 16))
        assertNull(readWaveform(unopened, 0, 1000, 0))
        assertNull(readWaveform(unopened, 0, 1000, Int.MAX_VALUE))
        assertNull(readWaveform(unopened, Long.MAX_VALUE - 10, Long.MAX_VALUE, 16))
        assertNull(readClip16k(unopened, 0, 30_001))
        assertNull(readClip16k(unopened, -1, 1000))
    }

    @Test
    fun `signed mono clip uses source timing, drops preroll and stops at the end exclusive`() {
        val clip = Clip16k(2_000_000, 2_000_250)
        clip.add(pcm16(111, 222, -32768, -8192), 1_999_875, 16_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        clip.add(pcm16(8192, 16384, 777), 2_000_125, 16_000, 1, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(-1f, -.25f, .25f, .5f), clip.finish(), .00001f)
    }

    @Test
    fun `clip mixes signed stereo without peak normalization and trims the unavailable tail`() {
        val clip = Clip16k(0, 1000)
        clip.add(pcm16(0, -16384, 8192, 8192), 0, 16_000, 2, AudioFormat.ENCODING_PCM_16BIT)
        assertArrayEquals(floatArrayOf(-.25f, .25f), clip.finish(), .00001f)
        assertNull(Clip16k(0, 1000).finish())
    }

    private fun pcm16(vararg samples: Short): ByteBuffer =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            asShortBuffer().put(samples)
        }
}
