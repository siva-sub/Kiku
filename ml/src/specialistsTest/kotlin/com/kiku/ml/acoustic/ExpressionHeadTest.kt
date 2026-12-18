package com.kiku.ml.acoustic

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExpressionHeadTest {
    /** Same public 16 kHz mono PCM16 WAV and verified local derivative as the offline benchmarks. */
    @Test
    fun `real dynamic graph emits finite logits at the shortest and longest eligible durations`() {
        val directory = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to enable public audio fixtures", !directory.isNullOrBlank())
        val root = File(requireNotNull(directory))
        val graph = root.resolve("ser/emotion2vec/emotion2vec-dynamic.onnx")
        val head = root.resolve("ser/emotion2vec/emotion2vec_head.json")
        val wave = root.resolve("en/test_wavs/0.wav")
        assumeTrue("Use the local emotion2vec+ evaluation set", graph.isFile && head.isFile && wave.isFile)
        val samples = ByteBuffer.wrap(wave.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(samples.getInt(24) == 16_000 && samples.getInt(36) == 0x61746164)
        samples.position(44)
        val pcm = FloatArray(96_000) { samples.short / 32768f }
        openExpressionModel(graph, head).use { model ->
            for (size in listOf(16_000, 96_000)) {
                val scores = model.predict(pcm.copyOf(size))
                assertEquals(9, scores.size)
                assertTrue(scores.all { it.isFinite() } && scores.toSet().size > 1)
            }
        }
    }

    private fun params(): String {
        val classes = listOf(
            "angry", "disgusted", "fearful", "happy", "neutral", "other", "sad", "surprised", "unknown"
        )
        val labels = classes.joinToString { "\"$it\"" }
        val weight = classes.indices.joinToString { row ->
            val cols = (0..767).joinToString { if (it == row) "2" else "0" }
            "[$cols]"
        }
        return """{"labels":[$labels],"weight":[$weight],"bias":[0,0,0,0,0,0,0,0,1]}"""
    }

    @Test
    fun `average all feature frames before applying the complete nine-way head`() {
        val head = ExpressionHead(params().reader())
        val frames = FloatArray(2 * 768).also { it[3] = 2f; it[771] = 4f }
        val scores = head.logits(FloatBuffer.wrap(frames))
        assertEquals(9, scores.size)
        assertEquals(6f, scores[3], 0f)
        assertEquals(1f, scores[8], 0f)
    }

    @Test
    fun `reject unknown label order incomplete features and nonfinite outputs`() {
        assertThrows(IllegalArgumentException::class.java) {
            ExpressionHead(params().replace("happy", "neutral").reader())
        }
        val head = ExpressionHead(params().reader())
        assertThrows(IllegalArgumentException::class.java) { head.logits(FloatBuffer.allocate(767)) }
        val invalid = FloatBuffer.allocate(768).put(0, Float.POSITIVE_INFINITY)
        assertThrows(IllegalArgumentException::class.java) { head.logits(invalid) }
    }
}
