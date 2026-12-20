package com.kiku.ml.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel.MapMode.READ_ONLY
import kotlin.math.log10

class AudioGraphTest {
    @Test
    fun `wrong lengths and a same-size untrusted model are refused before inference`() {
        for (graph in AudioGraph.entries) {
            assertThrows(IllegalStateException::class.java) { graph.open(ByteBuffer.allocateDirect(19)) }
        }
        val corrupt = ByteBuffer.allocateDirect(5_693_672)
        assertThrows(IllegalStateException::class.java) { AudioGraph.NEAR_FIELD.open(corrupt) }
    }

    @Test
    fun `streaming caches reproduce the public speech reference from a fresh session`() {
        val root = evaluation()
        val input = root.resolve("113/reference/voice_0.f32").samples()
        val expected = root.resolve("113/jvm/near_0.f32").samples()
        val model = root.resolve("113/rvc/nearfield_v5.onnx").mapped()
        repeat(2) {
            val window = AudioGraph.NEAR_FIELD.open(model)
            window.use {
                assertThrows(IllegalArgumentException::class.java) { window.run(input) }
                val output = FloatArray(input.size)
                val padded = input.copyOf((input.size + 255) / 256 * 256 + 256)
                for (i in padded.indices step 256) {
                    val frame = window.run(padded.copyOfRange(i, i + 256))
                    if (i > 0) frame.copyInto(output, i - 256, 0, minOf(256, output.size - i + 256))
                }
                assertArrayEquals(expected, output, 1e-5f)
            }
            assertThrows(IllegalStateException::class.java) { window.run(input.copyOf(256)) }
        }
    }

    @Test
    fun `FRCRN returns one finite estimate with no history from other windows`() {
        val root = evaluation().resolve("114/fr")
        val input = root.resolve("audio.f32le").samples()
        val expected = root.resolve("enhanced.f32le").samples()
        val model = root.resolve("frcrn_se_16k.onnx").mapped()
        AudioGraph.FRCRN.open(model).use { window ->
            val first = window.run(input)
            assertEquals(input.size, first.size)
            assertTrue(first.all { it.isFinite() })
            val core = 3840 until 28_160
            val signal = core.sumOf { expected[it].toDouble() * expected[it] }
            val noise = core.sumOf { val error = (expected[it] - first[it]).toDouble(); error * error }
            val snr = 10 * log10(signal / noise)
            assertTrue("Retained FRCRN core SNR $snr dB", snr > 65)
            assertFalse(first.contentEquals(window.run(input.reversedArray())))
            assertArrayEquals(first, window.run(input), 1e-5f)
        }
    }

    private fun evaluation(): File {
        val dir = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to the public evaluation directory", !dir.isNullOrBlank())
        return File(requireNotNull(dir))
    }

    private fun File.mapped(): ByteBuffer {
        assumeTrue("Provide public audio graph fixtures", isFile)
        return inputStream().use { it.channel.map(READ_ONLY, 0, length()) }
    }

    private fun File.samples(): FloatArray {
        val buffer = mapped().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }
}
