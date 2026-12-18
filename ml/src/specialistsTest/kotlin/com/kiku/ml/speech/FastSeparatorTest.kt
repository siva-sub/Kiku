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
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.sqrt

class FastSeparatorTest {
    @Test
    fun `unsupported turns never open the fast graph or truncate the mixture`() {
        val separator = FastSeparator(File("missing-graph.onnx"))
        separator.use {
            for (count in listOf(0, 7_999, 64_001, 192_000)) {
                val audio = FloatArray(count) { if (it % 2 == 0) -0.3f else 0.1f }
                val original = audio.copyOf()
                assertTrue(separator.separate(audio).isEmpty())
                assertArrayEquals(original, audio, 0f)
            }
            for (invalid in listOf(Float.NaN, Float.NEGATIVE_INFINITY, -1.01f, 1.01f)) {
                val audio = FloatArray(32_000) { if (it % 2 == 0) -0.3f else 0.1f }
                audio[audio.lastIndex] = invalid
                assertTrue(separator.separate(audio).isEmpty())
            }
            assertTrue(separator.separate(FloatArray(32_000)).isEmpty())
        }
        separator.close()
        assertThrows(IllegalStateException::class.java) { separator.separate(FloatArray(32_000)) }
    }

    @Test
    fun `shared gain trims stride padding without changing polarity or relative levels`() {
        val a = floatArrayOf(0.4f, -0.4f, 0.2f, -0.2f, 0f)
        val b = floatArrayOf(0.1f, 0.1f, -0.1f, -0.1f, 0f)
        val mixed = FloatArray(a.size) { a[it] + b[it] }
        val raw = FloatArray(32) { 9e7f }
        for (i in a.indices) {
            raw[i] = -a[i] * 1e6f
            raw[16 + i] = b[i] * 1e6f
        }
        val tracks = fastTracks(mixed, FloatBuffer.wrap(raw))
        assertEquals(2, tracks.size)
        assertArrayEquals(FloatArray(a.size) { -2 * a[it] }, tracks.first(), 1e-6f)
        assertArrayEquals(FloatArray(b.size) { 2 * b[it] }, tracks.last(), 1e-6f)
    }

    @Test
    fun `malformed blank nonfinite duplicate and unrelated predictions request the full fallback`() {
        val a = FloatArray(16) { if (it and 1 == 0) 0.2f else -0.2f }
        val b = FloatArray(16) { if (it and 2 == 0) 0.3f else -0.3f }
        val mixed = FloatArray(16) { a[it] + b[it] }
        val other = FloatArray(16) { if (it and 4 == 0) 0.5f else -0.5f }
        val bad = listOf(
            a, a + b + 1f, a + FloatArray(16), FloatArray(16) { 1f } + b, a + a,
            a + FloatArray(16) { -2 * a[it] }, other + a, a + FloatArray(16) { b[it] * 1e-12f },
            a + b.copyOf().apply { this[15] = Float.NaN }, a.copyOf().apply { this[0] = Float.POSITIVE_INFINITY } + b
        )
        for (output in bad) assertTrue(fastTracks(mixed, FloatBuffer.wrap(output)).isEmpty())
    }

    /** Public VoxNexus controls, same offset and RMS as the compact worker probe. */
    @Test
    fun `one W8 session separates both real voices at their original offsets even across odd lengths`() {
        val directory = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to the public evaluation directory", !directory.isNullOrBlank())
        val root = File(requireNotNull(directory))
        val model = root.resolve("lightsep/convtasnet_w8.onnx")
        assumeTrue("Provide the W8 derivative from hf-lightsep", model.isFile)
        val en = pcm(root.resolve("en/test_wavs/0.wav"))
        val zh = pcm(root.resolve("zh/test_wavs/0.wav"))
        val separator = FastSeparator(model)
        separator.use {
            for ((start, size) in listOf(32_000 to 48_000, 32_000 to 47_999, 0 to 64_000)) {
                val a = balanced(en.copyOfRange(start, start + size))
                val b = balanced(zh.copyOfRange(start, start + size))
                val mixed = FloatArray(size) { a[it] + b[it] }
                val original = mixed.copyOf()
                val begin = System.nanoTime()
                val tracks = separator.separate(mixed)
                val elapsed = (System.nanoTime() - begin) / 1_000_000
                assertArrayEquals(original, mixed, 0f)
                assertEquals(2, tracks.size)
                assertTrue(tracks.all { track -> track.size == size && track.all { it in -0.8f..0.8f } })
                assertEquals(0.8f, tracks.maxOf { track -> track.maxOf { abs(it) } }, 1e-6f)
                val agreement = (0..1).maxOf { i -> minOf(cosine(a, tracks[i]), cosine(b, tracks[1 - i])) }
                println("W8 samples=$size min_abs_cosine=$agreement wall_ms=$elapsed")
                assertTrue("Both tracks must match their own clean reference", agreement > 0.95)
            }
        }
        separator.close()
        assertThrows(IllegalStateException::class.java) { separator.separate(en.copyOf(48_000)) }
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
