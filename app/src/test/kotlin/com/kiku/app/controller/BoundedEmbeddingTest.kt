package com.kiku.app.controller

import com.kiku.ml.embedding.EmbeddingException
import com.kiku.ml.embedding.EmbeddingFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BoundedEmbeddingTest {
    @Test fun longSectionsKeepBothHalvesAndNormalizeWithoutChangingTheCitedChunk() = runBlocking {
        val inputs = mutableListOf<String>()
        val words = "Alpha ".repeat(200) + "Bravo ".repeat(200)
        val actual = boundedEmbedding(words) { text ->
            if (text.length > 700) throw EmbeddingException(EmbeddingFailure.INPUT_TOO_LONG, "over limit")
            inputs.add(text)
            if (text.startsWith("Alpha")) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f)
        }
        assertEquals(words, inputs.joinToString(""))
        assertArrayEquals(floatArrayOf(0.707107f, 0.707107f), actual, 0.0001f)
    }

    @Test fun anUnrelatedFailureIsNotRetried() = runBlocking {
        val error = EmbeddingException(EmbeddingFailure.MODEL_LOAD_FAILED, "bad weights")
        var calls = 0
        val actual = runCatching { boundedEmbedding("very long ".repeat(900)) { calls++; throw error } }
        assertSame(error, actual.exceptionOrNull())
        assertEquals(1, calls)
    }
}
