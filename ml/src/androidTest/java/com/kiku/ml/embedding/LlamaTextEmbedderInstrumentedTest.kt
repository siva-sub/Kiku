package com.kiku.ml.embedding

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.ml.text.TestModelPacks
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Real EmbeddingGemma-2 Q8_0 inference. The pinned ggml-org artifact declares 768 output dimensions and
 * mean pooling; a non-empty unit vector of that shape is the evidence, not a wrapper check.
 */
@RunWith(AndroidJUnit4::class)
class LlamaTextEmbedderInstrumentedTest {
    private fun modelFile(): File {
        val path =
            InstrumentationRegistry.getArguments().getString("kikuEmbeddingModel")
                ?: "/data/local/tmp/kiku-text-models/embeddinggemma-2-Q8_0.gguf"
        return File(path)
    }

    @Test
    fun embeddingIsNonEmptyAndUnitNormalised() =
        runBlocking {
            val file = modelFile()
            assumeTrue("provisioned embedding GGUF missing at ${file.absolutePath}", file.isFile)
            val embedder = LlamaTextEmbedder.open(TestModelPacks.embeddingModelLease(file))
            try {
                val first = embedder.embed("The 40-seat tier costs less per seat than the 25-seat tier.")
                val second = embedder.embed("Ana will confirm the SSO timeline by Friday.")
                assertTrue("expected a real vector, got ${first.size} elements", first.isNotEmpty())
                assertEquals("EmbeddingGemma text vectors are 768-dimensional", 768, first.size)
                val norm = sqrt(first.sumOf { it.toDouble() * it.toDouble() })
                assertTrue("vector must be unit-normalised, norm=$norm", abs(norm - 1.0) < 1e-4)
                assertFalse("different text must not produce the same vector", first.contentEquals(second))
                assertTrue(second.all { it.isFinite() })
            } finally {
                embedder.close()
            }
        }

    @Test
    fun overContextInputIsRefusedRatherThanTruncated() =
        runBlocking {
            val file = modelFile()
            assumeTrue("provisioned embedding GGUF missing at ${file.absolutePath}", file.isFile)
            val embedder = LlamaTextEmbedder.open(TestModelPacks.embeddingModelLease(file))
            try {
                val tooLong = "meeting ".repeat(10_000)
                val failure = runCatching { embedder.embed(tooLong) }.exceptionOrNull()
                assertTrue("expected EmbeddingException, got $failure", failure is EmbeddingException)
                assertEquals(EmbeddingFailure.INPUT_TOO_LONG, (failure as EmbeddingException).failure)
            } finally {
                embedder.close()
            }
        }
}
