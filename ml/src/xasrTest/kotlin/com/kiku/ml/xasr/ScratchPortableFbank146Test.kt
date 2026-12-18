package com.kiku.ml.xasr

import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Compare the independent portable training implementation with arbitrary JVM PCM deliveries. */
class ScratchPortableFbank146Test {
    @Test
    fun lockedPortableTrainingAndKotlinWaveformPath() {
        val root = System.getProperty("kiku.portable146.fixture")
        assumeNotNull(root)
        val p = File(checkNotNull(root))
        val w = File(checkNotNull(System.getProperty("kiku.wave143.fixture")))
        val pin = checkNotNull(System.getProperty("kiku.portable146.sealSha256"))
        val pv = JsonParser.parseString(bytes(File(p, "portable-seal.json"), pin).decodeToString()).asJsonObject
        val waveSha = "1501f5d97ff25a6a0f78bf340d712d88aee4ca115ddf577e2715592e16798a6c"
        val wv = JsonParser.parseString(bytes(File(w, "wave-seal.json"), waveSha).decodeToString()).asJsonObject
        assertEquals(waveSha, pv.get("wave_seal_sha256").asString)
        assertEquals("kiku-scratch-fbank143-portable-v1", pv.get("portable_contract").asString)
        assertTrue(!pv.get("held_opened").asBoolean && !wv.get("held_opened").asBoolean)
        val samples = ByteBuffer.wrap(bytes(File(w, "pcm.f32le"), wv.get("originals_pcm_sha256").asString)).order(ByteOrder.LITTLE_ENDIAN)
        val values = ByteBuffer.wrap(bytes(File(p, "portable.f32le"), pv.get("sha256_f32le").asString)).order(ByteOrder.LITTLE_ENDIAN)
        val clips = wv.getAsJsonArray("samples_per_clip").map { it.asInt }
        assertEquals(153, clips.size)
        assertEquals(29_661_969, clips.sum())
        val s = ScratchFbank143()
        val rng = Random(418146)
        var max = 0f
        var maxEof = 0f
        var frames = 0
        var bitExact = 0L
        var deviations = 0L
        var eof = 0
        var maxOverlap = 0
        val begin = System.nanoTime()
        for (n in clips) {
            s.reset()
            var cur = 0
            fun audit(rows: Array<FloatArray>, final: Boolean) {
                for (row in rows) {
                    assertEquals(80, row.size)
                    frames++
                    cur++
                    if (final) eof++
                    for (v in row) {
                        val d = values.float
                        val a = abs(v - d)
                        check(a.isFinite())
                        if (v.toRawBits() == d.toRawBits()) bitExact++
                        if (a > 1e-5f) deviations++
                        max = maxOf(max, a)
                        if (final) maxEof = maxOf(maxEof, a)
                    }
                }
            }
            var left = n
            while (left > 0) {
                val step = minOf(left, rng.nextInt(1, 4097))
                val a = FloatArray(step) { samples.float }
                audit(s.push(a), false)
                assertTrue(s.push(floatArrayOf()).isEmpty())
                maxOverlap = maxOf(maxOverlap, s.bufferedSamples)
                left -= step
            }
            audit(s.finish(), true)
            assertTrue(s.finish().isEmpty())
            assertEquals((n + 80) / 160, cur)
        }
        assertTrue(!samples.hasRemaining() && !values.hasRemaining())
        println("portable146 clips=${clips.size} frames=$frames eof_frames=$eof fp32_bits_equal=$bitExact error_gt_1e5=$deviations max_abs=$max max_eof_abs=$maxEof buffers=$maxOverlap elapsed_ns=${System.nanoTime() - begin}")
        assertEquals(185395, frames)
        assertTrue(maxOverlap <= 399)
        assertEquals(0L, deviations)
    }

    private fun bytes(file: File, expected: String): ByteArray = file.readBytes().also { x ->
        val pin = MessageDigest.getInstance("SHA-256").digest(x).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        assertEquals(expected, pin)
    }
}
