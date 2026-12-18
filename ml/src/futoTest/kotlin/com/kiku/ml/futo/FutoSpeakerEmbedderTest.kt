package com.kiku.ml.futo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Runs the real exported `sv.onnx` on the JVM (desktop ONNX Runtime) when the model directory is present.
 *
 * The graph needs its 382 MB external weights file, which is not committed; set `kiku.futo.model` (or put the
 * two files in `/tmp/futo-sv`) to run it. Without the model the test is skipped rather than passed.
 */
class FutoSpeakerEmbedderTest {

    private val modelDir: File = File(
        System.getProperty("kiku.futo.model") ?: System.getenv("FUTO_SV_DIR") ?: "/tmp/futo-sv"
    )

    private fun tone(hz: Double, seed: Int): FloatArray {
        val random = java.util.Random(seed.toLong())
        return FloatArray(48_000) { index ->
            (0.2 * sin(2 * PI * hz * index / 16_000.0) + (random.nextDouble() - 0.5) * 0.01).toFloat()
        }
    }

    private fun norm(vector: FloatArray): Double {
        var sum = 0.0
        for (value in vector) sum += value.toDouble() * value
        return sqrt(sum)
    }

    @Test
    fun `the real head returns a unit 512-d embedding and similar audio is closer than different audio`() = runTest {
        assumeTrue("sv model not present at $modelDir", File(modelDir, "sv.onnx").isFile &&
            File(modelDir, "asr4all.onnx.data").isFile)
        val embedder = FutoSpeakerEmbedder(modelDir)
        try {
            embedder.prepare({}, {})
            val a = embedder.embed(tone(220.0, seed = 1))
            val b = embedder.embed(tone(220.0, seed = 2))
            val c = embedder.embed(tone(660.0, seed = 3))
            assertEquals(512, a.size)
            assertEquals(1.0, norm(a), 0.01)
            val same = a.indices.sumOf { a[it].toDouble() * b[it] }
            val different = a.indices.sumOf { a[it].toDouble() * c[it] }
            assertTrue("same-ish audio should be closer ($same vs $different)", same > different)
            assertTrue("embedding should be strongly similar for similar input, got $same", same > 0.9)
        } finally {
            embedder.close()
        }
    }

    @Test
    fun `short audio is padded to three seconds instead of rejected`() = runTest {
        assumeTrue(
            "sv model not present at $modelDir",
            File(modelDir, "sv.onnx").isFile && File(modelDir, "asr4all.onnx.data").isFile
        )
        val embedder = FutoSpeakerEmbedder(modelDir)
        try {
            embedder.prepare({}, {})
            val embedding = embedder.embed(tone(300.0, seed = 4).copyOf(8_000))
            assertEquals(512, embedding.size)
            assertEquals(1.0, norm(embedding), 0.01)
        } finally {
            embedder.close()
        }
    }
}
