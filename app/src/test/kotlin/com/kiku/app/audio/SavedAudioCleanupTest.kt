package com.kiku.app.audio

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SavedAudioCleanupTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `decoder lookahead does not shift the other side of a stereo meeting`() {
        val original = temp.newFile("meeting.m4a").apply { writeText("original") }
        val copies = AudioCopies(original)
        val model = object : MicDenoiser {
            var delayed = ShortArray(0)
            override fun process(samples: ShortArray): ShortArray {
                val all = delayed + samples
                delayed = all.copyOfRange(all.size - 1, all.size)
                return ShortArray(all.size - 1) { (all[it] / 2).toShort() }
            }
            override fun finish() = shortArrayOf((delayed.single() / 2).toShort())
        }
        copies.publish { output ->
            val sink = CleanedPcm(output, model)
            sink.add(pcm(606, -321, -500, 400), 0, 16000, 2, PCM16)
            sink.add(pcm(900, 700), 125, 16000, 2, PCM16)
            sink.finish()
        }
        val versions = copies.versions()
        assertFalse(versions.useCleaned)
        val data = ByteBuffer.wrap(requireNotNull(versions.cleaned).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44 + 12, data.limit())
        for ((index, sample) in listOf(303, -321, -250, 400, 450, 700).withIndex()) {
            assertEquals(sample, data.getShort(44 + index * 2).toInt())
        }
        assertEquals("original", original.readText())
    }

    @Test
    fun `unsupported rate or partial stereo frames cannot publish a shortened recording`() {
        val copies = AudioCopies(temp.newFile("recording.wav").apply { writeText("source") })
        assertThrows(IllegalArgumentException::class.java) {
            copies.publish { CleanedPcm(it, GentleDenoiser()).add(pcm(213, -85), 0, 48000, 1, PCM16) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            copies.publish { CleanedPcm(it, GentleDenoiser()).add(pcm(111, -321, -9), 0, 16000, 2, PCM16) }
        }
        assertNull(copies.versions().cleaned)
    }

    private fun pcm(vararg data: Short): ByteBuffer = ByteBuffer.allocate(data.size * 2).apply {
        order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(data)
    }

    private companion object { const val PCM16 = AudioFormat.ENCODING_PCM_16BIT }
}
