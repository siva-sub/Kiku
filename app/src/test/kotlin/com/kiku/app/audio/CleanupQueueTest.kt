package com.kiku.app.audio

import android.media.AudioFormat
import com.kiku.ml.audio.AudioWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class CleanupQueueTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `personal and enhanced lookahead preserve every stereo sample across packets`() {
        var previous = FloatArray(256)
        personalDenoiser {
            AudioWindow { frame -> previous.also { previous = frame.copyOf() } }
        }.use { checkStereo(it) }
        enhancedDenoiser { AudioWindow { it } }.use { checkStereo(it) }
    }

    private fun checkStereo(filter: MicDenoiser) {
        val file = temp.newFile()
        val frames = 28_159 + 24_320 * 5 + 1
        RandomAccessFile(file, "rw").use { output ->
            val wav = CleanWave(output)
            val sink = CleanedPcm(wav, filter)
            sink.begin(frames * 1_000_000L / 16_000, 2)
            sink.add(stereo(0, 28_159), 0, 16_000, 2, PCM16)
            sink.add(stereo(28_159, frames), 1_759_938, 16_000, 2, PCM16)
            sink.finish()
            assertFalse(filter.degraded)
            wav.seal()
        }
        val wav = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(4 * frames, wav.getInt(40))
        assertEquals(stereo(0, frames), wav.position(44))
    }

    @Test
    fun `a stalled processor cannot queue an entire recording or return future frames`() {
        for (overshoot in listOf(false, true)) {
            val stalled = object : MicDenoiser {
                override fun process(samples: ShortArray) = if (overshoot) samples + 3.toShort() else ShortArray(0)
                override fun finish() = error("invalid backlog")
            }
            RandomAccessFile(temp.newFile(), "rw").use { output ->
                val sink = CleanedPcm(CleanWave(output), stalled)
                assertThrows(IllegalStateException::class.java) {
                    sink.add(stereo(0, 28_160), 0, 16_000, 2, PCM16)
                }
            }
        }
    }

    @Test
    fun `cancel after the last packet avoids starting expensive final inference`() {
        var cancelled = false
        val model = object : MicDenoiser {
            override fun process(samples: ShortArray) = ShortArray(0)
            override fun finish(): ShortArray = error("cancelled")
        }
        RandomAccessFile(temp.newFile(), "rw").use { output ->
            val sink = CleanedPcm(CleanWave(output), model, checkActive = {
                if (cancelled) throw CancellationException()
            })
            sink.add(stereo(0, 117), 0, 16_000, 2, PCM16)
            cancelled = true
            assertThrows(CancellationException::class.java) { sink.finish() }
        }
    }

    private fun stereo(start: Int, end: Int): ByteBuffer = ByteBuffer.allocate(4 * (end - start)).apply {
        order(ByteOrder.LITTLE_ENDIAN)
        for (i in start until end) putShort((i * 19 - 7).toShort()).putShort((i * -43 + 3).toShort())
        flip()
    }

    private companion object { const val PCM16 = AudioFormat.ENCODING_PCM_16BIT }
}
