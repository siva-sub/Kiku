package com.kiku.pipeline.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a reader hears at playback is decided here, so the mix and the WAV header are both asserted. */
class MixdownTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun shorts(vararg values: Int) = ShortArray(values.size) { values[it].toShort() }

    @Test
    fun `the mix is stereo with the microphone on the left and them on the right`() {
        val mixed = Mixdown.interleave(shorts(100, 200), shorts(-100, -200))
        assertEquals(4, mixed.size)
        assertEquals(100, mixed[0].toInt()) // left, from the mic
        assertEquals(-100, mixed[1].toInt()) // right, from them
        assertEquals(200, mixed[2].toInt())
        assertEquals(-200, mixed[3].toInt())
    }

    @Test
    fun `a stream that stopped early is padded with silence, not truncated`() {
        val mixed = Mixdown.interleave(shorts(1, 2, 3), shorts(9))
        assertEquals(6, mixed.size)
        assertEquals(9, mixed[1].toInt())
        assertEquals(0, mixed[3].toInt()) // them has no third frame
        assertEquals(0, mixed[5].toInt())
    }

    @Test
    fun `gain scales a quiet stream and clips instead of wrapping`() {
        val boosted = Mixdown.interleave(shorts(1_000), shorts(0), gainMe = 2.0)
        assertEquals(2_000, boosted[0].toInt())

        val clipped = Mixdown.interleave(shorts(30_000), shorts(0), gainMe = 4.0)
        assertEquals(Short.MAX_VALUE.toInt(), clipped[0].toInt())

        val negative = Mixdown.interleave(shorts(-30_000), shorts(0), gainMe = 4.0)
        assertEquals(Short.MIN_VALUE.toInt(), negative[0].toInt())
    }

    @Test
    fun `a wav header is canonical and its sizes describe the data exactly`() {
        val dataFrames = 500
        val header = Mixdown.wavHeader(dataFrames * 4, channels = 2, sampleRateHz = 16_000)
        assertEquals(44, header.size)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val riff = ByteArray(4).also { buffer.get(it) }
        assertEquals("RIFF", String(riff, Charsets.US_ASCII))
        assertEquals(36 + dataFrames * 4, buffer.int)
        val wave = ByteArray(4).also { buffer.get(it) }
        assertEquals("WAVE", String(wave, Charsets.US_ASCII))
        ByteArray(4).also { buffer.get(it) } // "fmt "
        assertEquals(16, buffer.int) // fmt chunk size
        assertEquals(1, buffer.short.toInt()) // PCM
        assertEquals(2, buffer.short.toInt()) // channels
        assertEquals(16_000, buffer.int) // sample rate
        assertEquals(64_000, buffer.int) // byte rate = 16000 * 2 * 2
        assertEquals(4, buffer.short.toInt()) // block align
        assertEquals(16, buffer.short.toInt()) // bits per sample
    }

    @Test
    fun `muxing two tapes produces a playable wav of the longer duration`() {
        val me = PcmTape(File(tmp.root, "me.pcm")).also { it.append(shorts(1, 2, 3, 4)) }
        val them = PcmTape(File(tmp.root, "them.pcm")).also { it.append(shorts(5, 6)) }
        val out = File(tmp.root, "mix.wav")

        val bytes = Mixdown.muxTapes(me, them, out, chunkSamples = 2)

        assertEquals(44 + 4 * 4, bytes.toInt())
        assertEquals(bytes, out.length())
        val buffer = ByteBuffer.wrap(out.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(40)
        assertEquals(16, buffer.int) // data chunk size = 4 frames * 4 bytes
        buffer.position(44)
        assertEquals(1, buffer.short.toInt()) // frame 0 left
        assertEquals(5, buffer.short.toInt()) // frame 0 right
        assertEquals(2, buffer.short.toInt()) // frame 1 left
        assertEquals(6, buffer.short.toInt()) // frame 1 right
        assertEquals(3, buffer.short.toInt()) // frame 2 left, them silent
        assertEquals(0, buffer.short.toInt())
    }

    @Test
    fun `peak reports the loudest sample and ignores silence`() {
        assertEquals(1f, Mixdown.peak(shorts(0, Short.MAX_VALUE.toInt())), 0.0001f)
        assertEquals(0f, Mixdown.peak(shorts(0, 0, 0)), 0.0001f)
        assertEquals(0.5f, Mixdown.peak(shorts(0, -16_383)), 0.01f)
        assertEquals(0f, Mixdown.peak(ShortArray(0)))
    }

    @Test
    fun `an empty mix writes a valid header with no data`() {
        val out = File(tmp.root, "empty.wav")
        val bytes = Mixdown.writeWav(out, ShortArray(0))
        assertEquals(44L, bytes)
        assertTrue(out.readBytes().copyOfRange(0, 4).contentEquals("RIFF".toByteArray(Charsets.US_ASCII)))
    }
}
