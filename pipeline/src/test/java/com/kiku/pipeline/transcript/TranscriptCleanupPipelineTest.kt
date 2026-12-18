package com.kiku.pipeline.transcript

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptCleanupPipelineTest {

    private class FakeModel(private val answer: String?, private val throws: Boolean = false) : TranscriptCleanup {
        override suspend fun clean(text: String): String {
            if (throws) error("runtime unavailable")
            return answer ?: text
        }
    }

    @Test
    fun `rules run even without a model`() = runTest {
        val pipeline = TranscriptCleanupPipeline()
        val outcome = pipeline.clean("uh I think so")
        assertEquals("I think so", outcome.text)
        assertEquals(TranscriptCleanupPipeline.Stage.RULES, outcome.stage)
    }

    @Test
    fun `an accepted model answer replaces the rules text`() = runTest {
        val pipeline = TranscriptCleanupPipeline(FakeModel("Let's ship it Friday."))
        val outcome = pipeline.clean("Let's ship it Thursday, no, Friday.")
        assertEquals("Let's ship it Friday.", outcome.text)
        assertEquals(TranscriptCleanupPipeline.Stage.MODEL, outcome.stage)
    }

    @Test
    fun `a rejected model answer falls back to the rules text`() = runTest {
        val pipeline = TranscriptCleanupPipeline(FakeModel("the total was $2,345"))
        val outcome = pipeline.clean("uh the total was $23,450")
        assertEquals("the total was $23,450", outcome.text)
        assertEquals(TranscriptCleanupPipeline.Stage.GUARDED, outcome.stage)
    }

    @Test
    fun `a model failure keeps the rules text`() = runTest {
        val pipeline = TranscriptCleanupPipeline(FakeModel("", throws = true))
        val outcome = pipeline.clean("um hello there")
        assertEquals("hello there", outcome.text)
        assertEquals(TranscriptCleanupPipeline.Stage.RULES, outcome.stage)
    }

    @Test
    fun `a blank transcript never reaches the model`() = runTest {
        val pipeline = TranscriptCleanupPipeline(FakeModel("invented text"))
        val outcome = pipeline.clean("   ")
        assertEquals("   ", outcome.text)
        assertEquals(TranscriptCleanupPipeline.Stage.RULES, outcome.stage)
    }
}
