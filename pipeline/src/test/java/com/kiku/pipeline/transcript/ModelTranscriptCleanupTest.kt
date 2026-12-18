package com.kiku.pipeline.transcript

import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTranscriptCleanupTest {

    private class FakeGenerator(private val transform: (String) -> String = { it }) : TextGenerator {
        override val providerId = "fake"
        val requests = mutableListOf<GenerationRequest>()

        override suspend fun generate(request: GenerationRequest): GeneratedText {
            requests += request
            return GeneratedText(transform(request.prompt), providerId, 0, 0)
        }

        override fun close() = Unit
    }

    @Test
    fun `a short transcript is one greedy request with the verbatim prompt`() = runTest {
        val generator = FakeGenerator()
        val outcome = ModelTranscriptCleanup(generator).clean("I'll review it tonight.")
        assertEquals("I'll review it tonight.", outcome)
        assertEquals(1, generator.requests.size)
        assertEquals(DictationCleanup.SYSTEM_PROMPT, generator.requests.single().system)
        assertTrue(generator.requests.single().greedy)
    }

    @Test
    fun `a long transcript is chunked and stitched in order`() = runTest {
        val generator = FakeGenerator()
        val transcript = (1..30).joinToString(" ") { "Sentence number $it is here." }
        val progress = mutableListOf<Pair<Int, Int>>()
        val outcome = ModelTranscriptCleanup(generator, maxWords = 20) { done, total -> progress += done to total }
            .clean(transcript)
        assertTrue(generator.requests.size > 1)
        assertTrue(progress.first() == 1 to generator.requests.size)
        assertEquals(generator.requests.size, progress.size)
        assertTrue(outcome.contains("Sentence number 30 is here."))
    }

    @Test
    fun `the model sees the rules-cleaned text it was given`() = runTest {
        val generator = FakeGenerator { it.uppercase() }
        val outcome = ModelTranscriptCleanup(generator).clean("hello there")
        assertEquals("HELLO THERE", outcome)
    }

    @Test
    fun `a blank transcript is handled without calling the model`() = runTest {
        val generator = FakeGenerator()
        assertEquals("", ModelTranscriptCleanup(generator).clean(""))
        assertTrue(generator.requests.isEmpty())
    }
}
