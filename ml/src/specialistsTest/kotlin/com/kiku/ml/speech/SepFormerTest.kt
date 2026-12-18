package com.kiku.ml.speech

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
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class SepFormerTest {
    @Test
    fun `round trip preserves phase and gain but rejects content above 4 kHz instead of folding it down`() {
        val mixed = FloatArray(8_001) { tone(it, 1_000) + tone(it, 6_000) }
        val down = HalfBandResampler.downsample(mixed)
        assertEquals(4_001, down.size)
        val restored = HalfBandResampler.upsample(down, mixed.size)
        assertEquals(mixed.size, restored.size)
        for (i in 64 until mixed.lastIndex - 64) assertEquals(tone(i, 1_000), restored[i], 0.0001f)
    }

    @Test
    fun `successive windows can swap sources and invert polarity without swapping speakers in the result`() {
        val mix = FloatArray(12_000) { tone(it * 2, 500) + tone(it * 2, 1_000) }
        val buffer = SeparationBuffer(mix)
        assertTrue(buffer.append(0, pair({ -3 * tone(it * 2, 500) }, { 7 * tone(it * 2, 1_000) })))
        assertTrue(buffer.append(4_000, pair({ -2 * tone(it * 2, 1_000) }, { 4 * tone(it * 2, 500) })))
        val sources = buffer.restore(24_000)
        for (i in 64 until 24_000 - 64) {
            assertEquals(tone(i, 500), sources[0][i], 0.0001f)
            assertEquals(tone(i, 1_000), sources[1][i], 0.0001f)
        }
    }

    @Test
    fun `partially cancelling voices can exceed full scale without clipping or changing relative gain`() {
        val a = { i: Int -> 5 * tone(i * 2, 500) }
        val b = { i: Int -> tone(i * 2, 1_000) - 3 * tone(i * 2, 500) }
        val mix = FloatArray(8_000) { a(it) + b(it) }
        val buffer = SeparationBuffer(mix)
        assertTrue(buffer.append(0, pair(a, b)))
        val (first, second) = buffer.restore(16_000)
        assertTrue(first.all { it in -1f..1f } && second.all { it in -1f..1f })
        val gain = first[4] / a(2)
        assertTrue(gain > 0f && gain < 1f)
        for (i in mix.indices) {
            assertEquals(gain * a(i), first[2 * i], 0.0001f)
            assertEquals(gain * b(i), second[2 * i], 0.0001f)
        }
    }

    @Test
    fun `nonfinite silent duplicate or ambiguous streams cannot masquerade as a separation`() {
        val a = { i: Int -> tone(i * 2, 500) }
        val b = { i: Int -> tone(i * 2, 1_000) }
        val mix = FloatArray(12_000) { a(it) + b(it) }
        for (bad in listOf(pair(a, { Float.NaN }), pair(a, { 0f }), pair(a, a))) {
            assertFalse(SeparationBuffer(mix).append(0, bad))
        }
        val buffer = SeparationBuffer(mix)
        assertTrue(buffer.append(0, pair(a, b)))
        // Independent differences across the overlap make both permutations equally plausible.
        val c = { i: Int -> tone(i * 2, 1_500) }
        assertFalse(buffer.append(4_000, pair({ mix[it] / 2 + c(it) }, { mix[it] / 2 - c(it) })))
    }

    /** Two real VoxNexus test recordings, equally weighted by RMS. No waveform or text leaves the test. */
    @Test
    fun `both languages improve over the mix on short odd and maximum length buffers in one session`() {
        val directory = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to the local evaluation directory", !directory.isNullOrBlank())
        val root = File(requireNotNull(directory))
        val en = readPcm(root.resolve("en/test_wavs/0.wav"))
        val zh = readPcm(root.resolve("zh/test_wavs/0.wav"))
        val length = minOf(en.size, zh.size)
        val first = balanced(en, length)
        val second = balanced(zh, length)
        OverlapDetector(root.resolve("osd/onnx/model.onnx")).use { detector ->
            val a = first.copyOfRange(32000, 80000)
            val b = second.copyOfRange(32000, 80000)
            assertFalse(detector.hasOverlap(a))
            assertFalse(detector.hasOverlap(b))
            assertTrue(detector.hasOverlap(FloatArray(a.size) { a[it] + b[it] }))
        }
        val separator = SepFormer(root.resolve("separator/sepformer_int8.onnx"))
        separator.use {
            for (count in listOf(32_000, length - 1, 12 * 16_000)) {
                val a = FloatArray(count) { first[it % length] }
                val b = FloatArray(count) { second[it % length] }
                verifyMixture(separator, a, b)
            }
            assertTrue(separator.separate(FloatArray(32_000)).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { separator.separate(first.copyOf(192_001)) }
            assertThrows(IllegalArgumentException::class.java) { separator.separate(floatArrayOf()) }
            for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1.01f, 1.01f)) {
                first[0] = invalid
                assertThrows(IllegalArgumentException::class.java) { separator.separate(first) }
            }
        }
        separator.close()
        assertThrows(IllegalStateException::class.java) { separator.separate(second) }
    }

    private fun verifyMixture(separator: SepFormer, a: FloatArray, b: FloatArray) {
        val mixed = FloatArray(a.size) { a[it] + b[it] }
        val original = mixed.copyOf()
        val cpuStart = cpuTicks()
        val start = System.nanoTime()
        val streams = separator.separate(mixed)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        val cpu = cpuTicks()
        val ticks = if (cpu != null && cpuStart != null) cpu - cpuStart else null
        assertArrayEquals(original, mixed, 0f)
        assertEquals(2, streams.size)
        for (stream in streams) {
            assertEquals(mixed.size, stream.size)
            assertTrue(stream.all { it in -1f..1f })
        }
        val gains = listOf(0, 1).map { i ->
            listOf(siSdr(a, streams[i]) - siSdr(a, mixed), siSdr(b, streams[1 - i]) - siSdr(b, mixed))
        }.maxBy { it.sum() }
        println("SepFormer ${mixed.size} samples: SI-SDR gains dB=$gains, wall=$elapsedMs ms, CPU ticks=$ticks")
        assertTrue("Both speakers should improve, got $gains dB", gains.all { it > 6.0 })
    }

    /** Scale-invariant SDR from the fraction of zero-mean estimate power explained by the reference. */
    private fun siSdr(reference: FloatArray, estimate: FloatArray): Double {
        val referenceMean = reference.average()
        val estimateMean = estimate.average()
        var dot = 0.0
        var xx = 0.0
        var yy = 0.0
        for (i in reference.indices) {
            val x = reference[i] - referenceMean
            val y = estimate[i] - estimateMean
            dot += x * y
            xx += x * x
            yy += y * y
        }
        return 10.0 * log10(dot * dot / (xx * yy - dot * dot))
    }

    private fun balanced(source: FloatArray, n: Int): FloatArray {
        val rms = sqrt(source.copyOf(n).sumOf { it.toDouble() * it } / n)
        return FloatArray(n) { (0.04 * source[it] / rms).toFloat() }
    }

    // Linux test workers report utime and stime in USER_HZ ticks, including native ORT pool threads.
    private fun cpuTicks(): Long? {
        val stat = File("/proc/self/stat")
        if (!stat.canRead()) return null
        val fields = stat.readText().substringAfterLast(") ").split(' ')
        return fields[11].toLong() + fields[12].toLong()
    }

    private fun readPcm(file: File): FloatArray {
        val pcm = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
        require(pcm.getInt(24) == 16_000 && pcm.getShort(34).toInt() == 16)
        // The Mandarin recording has a LIST chunk between its format and data chunks.
        pcm.position(12)
        while (pcm.remaining() >= 8) {
            val id = pcm.int
            val size = pcm.int
            if (id == 0x61746164) return FloatArray(size / 2) { pcm.short / 32_768f }
            pcm.position(pcm.position() + size + (size and 1))
        }
        error("Missing WAV data chunk")
    }

    private fun tone(i: Int, hz: Int): Float = (0.25 * sin(2.0 * PI * i * hz / 16_000)).toFloat()

    private fun pair(first: (Int) -> Float, second: (Int) -> Float): FloatBuffer =
        FloatBuffer.wrap(FloatArray(16_000) { if (it % 2 == 0) first(it / 2) else second(it / 2) })
}
