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

class ScratchWaveform143Test {
    @Test
    fun fixedCorpusOriginalWaveformsMatchFrozenCtc() {
        val root = System.getProperty("kiku.wave143.fixture")
        assumeNotNull(root)
        val wave = File(checkNotNull(root))
        val base = File(checkNotNull(System.getProperty("kiku.step142.fixture")))
        val waveSeal = File(wave, "wave-seal.json").readBytes()
        check(digest(waveSeal) == checkNotNull(System.getProperty("kiku.wave143.sealSha256")))
        val r = JsonParser.parseString(waveSeal.decodeToString()).asJsonObject
        val featureSeal = File(base, "seal.json").readBytes()
        check(digest(featureSeal) == r.get("feature_pack_sha256").asString)
        val p = JsonParser.parseString(featureSeal.decodeToString()).asJsonObject
        check(r.get("sample_rate").asInt == 16000 && !r.get("held_opened").asBoolean)
        val pcm = pinned(File(wave, "pcm.f32le"), r.get("originals_pcm_sha256").asString)
        val features = pinned(File(base, "features.f32le"), p.get("features_sha256").asString)
        val target = pinned(File(base, "argmax.i32le"), p.get("argmax_sha256").asString)
        val frames = p.getAsJsonArray("frames").map { it.asInt }
        val samples = r.getAsJsonArray("samples_per_clip").map { it.asInt }
        assertEquals(153, samples.size)
        assertEquals(29_661_969, samples.sum())
        assertEquals(frames, samples.map { (it + 80) / 160 })
        val graphSha = checkNotNull(System.getProperty("kiku.step142.graphSha256"))
        val graphBytes = checkNotNull(System.getProperty("kiku.step142.graphBytes")).toLong()
        val ctc = MessageDigest.getInstance("SHA-256")
        val rng = Random(904143)
        var maxError = 0f
        var maxTailError = 0f
        var overThreshold = 0
        var maxBuffer = 0
        var featureRows = 0
        var exactClips = 0
        var emitted = 0
        var tokenEqual = 0
        val begin = System.nanoTime()
        val fft = ScratchFbank143()
        ScratchWaveform143.open(File(base, "acoustic.onnx"), graphBytes, graphSha, p.get("vocabulary").asInt).use { stream ->
            for ((n, noFrames) in samples.zip(frames)) {
                fft.reset()
                stream.reset()
                var left = n
                var cur = 0
                val tokens = ArrayList<Int>()
                val expected = ArrayList<Int>()
                var prev = 0
                repeat((noFrames + 3) / 4) {
                    val id = target.int
                    if (id != 0 && id != prev) expected.add(id)
                    prev = id
                }
                fun compare(a: Array<FloatArray>, terminal: Boolean) {
                    for (row in a) {
                        assertEquals(80, row.size)
                        featureRows++
                        cur++
                        for (x in row) {
                            val diff = abs(features.float - x)
                            check(diff.isFinite())
                            maxError = maxOf(maxError, diff)
                            if (terminal) maxTailError = maxOf(maxTailError, diff)
                            if (diff > 1e-4f) overThreshold++
                        }
                    }
                }
                while (left > 0) {
                    val step = minOf(left, rng.nextInt(1, 2049))
                    val chunk = FloatArray(step) { pcm.float }
                    check(fft.push(floatArrayOf()).isEmpty() && stream.push(floatArrayOf()).isEmpty())
                    compare(fft.push(chunk), terminal = false)
                    tokens.addAll(stream.push(chunk).toList())
                    maxBuffer = maxOf(maxBuffer, fft.bufferedSamples)
                    left -= step
                }
                compare(fft.finish(), terminal = true)
                tokens.addAll(stream.finish().toList())
                assertTrue(fft.finish().isEmpty() && stream.finish().isEmpty())
                assertEquals(noFrames, cur)
                if (tokens == expected) exactClips++
                tokenEqual += tokens.zip(expected).count { it.first == it.second }
                emitted += tokens.size
                val le = ByteBuffer.allocate(4 * (tokens.size + 1)).order(ByteOrder.LITTLE_ENDIAN)
                le.putInt(tokens.size)
                tokens.forEach(le::putInt)
                ctc.update(le.array())
            }
            stream.reset()
            assertTrue(stream.finish().isEmpty())
        }
        assertTrue(maxBuffer <= 399)
        assertTrue(pcm.remaining() == 0 && features.remaining() == 0 && target.remaining() == 0)
        println("scratch-wave143 clips=${samples.size} samples=${samples.sum()} features=$featureRows max_abs_feature=$maxError max_tail_abs_feature=$maxTailError over_1e4=$overThreshold pcm_buffer=$maxBuffer exact_clips=$exactClips literal_positional_ids=$tokenEqual emitted_ids=$emitted paths_sha256=${hex(ctc.digest())} elapsed_ns=${System.nanoTime() - begin}")
        assertEquals(185395, featureRows)
        assertEquals("Number of mel values outside the reviewed 1e-4 absolute tolerance", 0, overThreshold)
        assertEquals(153, exactClips)
        assertEquals(15491, emitted)
    }

    private fun pinned(file: File, hash: String): ByteBuffer {
        val b = file.readBytes()
        check(digest(b) == hash) { "Unexpected private fixture bytes" }
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun digest(x: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(x))
    private fun hex(x: ByteArray) = x.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}
