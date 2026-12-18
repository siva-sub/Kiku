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

class ScratchWaveform144AuditTest {
    @Test
    fun privateReplayAuditsEveryRawIdAndExactKotlinPacketParity() {
        val root = System.getProperty("kiku.wave143.fixture")
        assumeNotNull(root)
        val wave = File(checkNotNull(root))
        val base = File(checkNotNull(System.getProperty("kiku.step142.fixture")))
        val w = JsonParser.parseString(read(wave, "wave-seal.json", WAVE).decodeToString()).asJsonObject
        val f = JsonParser.parseString(read(base, "seal.json", FEATURES).decodeToString()).asJsonObject
        assertEquals(FEATURES, w.get("feature_pack_sha256").asString)
        assertEquals(16000, w.get("sample_rate").asInt)
        assertTrue(!w.get("held_opened").asBoolean && !f.get("held_inputs_opened").asBoolean)
        val pcm = le(read(wave, "pcm.f32le", w.get("originals_pcm_sha256").asString))
        val feat = le(read(base, "features.f32le", f.get("features_sha256").asString))
        val raw = le(read(base, "argmax.i32le", f.get("argmax_sha256").asString))
        val sizes = w.getAsJsonArray("samples_per_clip").map { it.asInt }
        val clocks = f.getAsJsonArray("frames").map { it.asInt }
        assertEquals(153, sizes.size)
        assertEquals(29_661_969, sizes.sum())
        assertEquals(clocks, sizes.map { (it + 80) / 160 })
        val rawHash = MessageDigest.getInstance("SHA-256")
        val idsHash = MessageDigest.getInstance("SHA-256")
        val rng = Random(250144)
        val refEdge = floatArrayOf(-15.9f, -14f, -12f, -10f, -8f, -4f, 0f)
        val total = LongArray(refEdge.size + 1)
        val failing = LongArray(total.size)
        val worst = FloatArray(total.size)
        var rawFrames = 0
        var mismatch = 0
        var mismatchClips = 0
        var minMismatchMargin = Float.POSITIVE_INFINITY
        var maxMismatchMargin = 0f
        var ids = 0
        var expected = intArrayOf()
        var rawForClip = IntArray(0)
        var time = 0
        var elem = 0L
        val start = System.nanoTime()
        val offline = ScratchFbank143()
        val chunked = ScratchFbank143()
        ScratchWaveform143.open(File(base, "acoustic.onnx"), 49_922_882L, GRAPH, f.get("vocabulary").asInt) { id, margin ->
            check(time < expected.size && margin.isFinite() && margin >= 0f) { "Extra raw frame or invalid confidence margin" }
            rawForClip[time] = id
            if (id != expected[time]) {
                mismatch++
                minMismatchMargin = minOf(minMismatchMargin, margin)
                maxMismatchMargin = maxOf(maxMismatchMargin, margin)
            }
            time++
            rawFrames++
        }.use { stream ->
            for ((samples, frames) in sizes.zip(clocks)) {
                stream.reset()
                offline.reset()
                chunked.reset()
                val x = FloatArray(samples) { pcm.float }
                expected = IntArray((frames + 3) / 4) { raw.int }
                rawForClip = IntArray(expected.size)
                time = 0
                val single = offline.push(x) + offline.finish()
                assertEquals(frames, single.size)
                var pointer = 0
                val tokens = ArrayList<Int>()
                fun checkFrames(chunk: Array<FloatArray>) {
                    for (row in chunk) {
                        val other = single[pointer++]
                        for (i in row.indices) {
                            val a = row[i]
                            check(a.toRawBits() == other[i].toRawBits()) { "Frontend changed with packetization" }
                            val b = feat.float
                            val error = abs(a - b)
                            check(error.isFinite())
                            var band = 0
                            while (band < refEdge.size && b >= refEdge[band]) band++
                            total[band]++
                            if (error > 1e-4f) failing[band]++
                            worst[band] = maxOf(worst[band], error)
                            elem++
                        }
                    }
                }
                var offset = 0
                while (offset < x.size) {
                    val k = minOf(x.size - offset, rng.nextInt(1, 5000))
                    val packet = x.copyOfRange(offset, offset + k)
                    checkFrames(chunked.push(packet))
                    check(chunked.bufferedSamples <= 399)
                    tokens.addAll(stream.push(packet).toList())
                    offset += k
                }
                checkFrames(chunked.finish())
                tokens.addAll(stream.finish().toList())
                check(chunked.finish().isEmpty() && stream.finish().isEmpty())
                assertEquals(frames, pointer)
                assertEquals(expected.size, time)
                if (!expected.contentEquals(rawForClip)) mismatchClips++
                rawHash.update(codes(rawForClip))
                val collapsed = rawForClip.filterIndexed { i, id -> id != 0 && (i == 0 || id != rawForClip[i - 1]) }
                check(collapsed == tokens) { "The audit hook did not see the same CTC clock as collapse" }
                idsHash.update(codes(intArrayOf(tokens.size) + tokens.toIntArray()))
                ids += tokens.size
            }
            stream.reset()
            assertTrue(stream.finish().isEmpty())
        }
        assertTrue(!pcm.hasRemaining() && !feat.hasRemaining() && !raw.hasRemaining())
        assertEquals(46_403, rawFrames)
        assertEquals(14_831_600L, elem)
        val hash = hex(rawHash.digest())
        val collapsedHash = hex(idsHash.digest())
        println("wave144 raw_frames=$rawFrames raw_mismatches=$mismatch raw_mismatch_clips=$mismatchClips raw_sha256=$hash collapsed_ids=$ids collapsed_sha256=$collapsedHash sample_partition_bitwise_values=$elem mismatch_margin_min=$minMismatchMargin mismatch_margin_max=$maxMismatchMargin elapsed_ns=${System.nanoTime() - start}")
        println("wave144 ref_upper_boundaries=${refEdge.contentToString()} values=${total.contentToString()} over_1e4=${failing.contentToString()} max_abs=${worst.contentToString()}")
        assertEquals(COLLAPSED, collapsedHash)
        assertEquals(0, mismatch)
        assertEquals(f.get("argmax_sha256").asString, hash)
    }

    private fun read(dir: File, name: String, digest: String): ByteArray = File(dir, name).readBytes().also {
        require(hex(MessageDigest.getInstance("SHA-256").digest(it)) == digest) { "Wrong pinned private replay bytes $name" }
    }

    private fun codes(data: IntArray): ByteArray = ByteBuffer.allocate(data.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b ->
        data.forEach(b::putInt)
    }.array()

    private fun le(x: ByteArray): ByteBuffer = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN)
    private fun hex(x: ByteArray) = x.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    private companion object {
        const val WAVE = "1501f5d97ff25a6a0f78bf340d712d88aee4ca115ddf577e2715592e16798a6c"
        const val FEATURES = "8e312020d163c47e247c2e2f2f3cbfeab88802baae1c7ae1e199a0513312e459"
        const val GRAPH = "a8516d5818195e52f64c1b925e6fa54defb542e212c7058ea22632a1f45b1f0f"
        const val COLLAPSED = "50aa4cfa8c2d1660bacee3cb133e716e30a1d8b02d1f7391b1c7491c4107b7bc"
    }
}
