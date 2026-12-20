package com.kiku.ml.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

class QualitySeparatorTest {
    @Test
    fun `ineligible PCM cannot open the graph and close is final`() {
        val separator = QualitySeparator(File("missing.onnx"))
        separator.use {
            for (length in listOf(0, 7_999, 64_001, 192_000)) {
                assertTrue(it.separate(FloatArray(length) { i -> (i % 20 - 10) / 20f }).isEmpty())
            }
            val samples = FloatArray(8_000) { i -> (i % 20 - 10) / 20f }
            for (value in listOf(1.01f, -1.01f, Float.NaN, Float.NEGATIVE_INFINITY)) {
                samples[0] = value
                assertTrue(it.separate(samples).isEmpty())
            }
            assertTrue(it.separate(FloatArray(8_000)).isEmpty())
        }
        separator.close()
        assertThrows(IllegalStateException::class.java) { separator.separate(FloatArray(8_000)) }
    }

    @Test
    fun `a retry closes the previous separator before loading another and reuses a warm graph`() {
        val history = mutableListOf<String>()
        fun open(name: String): SpeechSeparator {
            history += "open $name"
            return object : SpeechSeparator {
                override fun separate(samples: FloatArray) = listOf(samples).also { history += name }
                override fun close() { history += "close $name" }
            }
        }
        val separators = ReplaySeparators()
        val quality = separators.route { open("quality") }
        val fast = separators.route { open("fast") }
        val broken = separators.route { error("missing") }
        assertEquals(null, separators.short(null, ::QualitySeparator))
        val optional = requireNotNull(separators.short(File("optional.onnx")) { error("ineligible") })
        val pcm = floatArrayOf(.2f, -.4f)
        assertTrue(history.isEmpty())
        separators.use {
            quality(pcm)
            assertTrue(optional(FloatArray(64_001) { i -> pcm[i % pcm.size] }).isEmpty())
            quality(pcm)
            fast(pcm)
            assertThrows(IllegalStateException::class.java) { broken(pcm) }
            quality(pcm)
        }
        separators.close()
        assertThrows(IllegalStateException::class.java) { fast(pcm) }
        assertEquals(listOf("open quality", "quality", "quality", "close quality", "open fast", "fast",
            "close fast", "open quality", "quality", "close quality"), history)
    }

    /** Same public English and Mandarin VoxNexus controls and RMS as the short Conv-TasNet test. */
    @Test
    fun `real FLA separates both voices on the original clock even off stride`() {
        val directory = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to the public evaluation directory", !directory.isNullOrBlank())
        val root = File(requireNotNull(directory))
        val model = root.resolve("113/flat/onnx_model.onnx")
        assumeTrue("Provide the research FLA-SepReformer-B graph", model.isFile)
        val en = pcm(root.resolve("en/test_wavs/0.wav"))
        val zh = pcm(root.resolve("zh/test_wavs/0.wav"))
        ReplaySeparators().use { separators ->
            val separate = requireNotNull(separators.short(model, ::QualitySeparator))
            for ((start, size) in listOf(32_000 to 8_000, 32_000 to 47_995, 0 to 64_000)) {
                val a = balanced(en.copyOfRange(start, start + size))
                val b = balanced(zh.copyOfRange(start, start + size))
                val mixed = FloatArray(size) { a[it] + b[it] }
                val original = mixed.copyOf()
                val begin = System.nanoTime()
                val tracks = separate(mixed)
                val elapsed = (System.nanoTime() - begin) / 1_000_000
                assertArrayEquals(original, mixed, 0f)
                assertEquals(2, tracks.size)
                assertTrue(tracks.all { track -> track.size == size && track.all { it in -1f..1f } })
                val agreement = (0..1).maxOf { i -> minOf(cosine(a, tracks[i]), cosine(b, tracks[1 - i])) }
                println("FLA samples=$size min_abs_cosine=$agreement wall_ms=$elapsed")
                assertTrue("Both sources should follow their own reference", agreement > .85)
            }
        }
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        val dot = a.indices.sumOf { a[it].toDouble() * b[it] }
        return abs(dot) / sqrt(a.sumOf { it.toDouble() * it } * b.sumOf { it.toDouble() * it })
    }

    private fun balanced(samples: FloatArray): FloatArray {
        val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        return FloatArray(samples.size) { (0.05 * samples[it] / rms).toFloat() }
    }

    private fun pcm(file: File): FloatArray {
        val data = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(data.getShort(20).toInt() == 1 && data.getShort(22).toInt() == 1)
        require(data.getInt(24) == 16_000 && data.getShort(34).toInt() == 16)
        data.position(12)
        while (data.remaining() >= 8) {
            val id = data.int
            val size = data.int
            if (id == 0x61746164) return FloatArray(size / 2) { data.short / 32_768f }
            data.position(data.position() + size + (size and 1))
        }
        error("Missing WAV data")
    }
}
