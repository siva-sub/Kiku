package com.kiku.pipeline.cleanup

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0018's batch cleaner may re-punctuate and true-case, and may not rewrite a word. */
class BatchTextCleanerTest {

    @Test
    fun `re-punctuation and casing are accepted when every word survives`() = runTest {
        val generator = ScriptedTextGenerator { request ->
            assertEquals(2, request.prompt.lines().count { it.isNotBlank() })
            ScriptedTextGenerator.answer("We ship today.\nAna will call.")
        }
        val result = BatchTextCleaner(generator).clean(
            listOf(utterance("u1", "we ship today"), utterance("u2", "ana will call"))
        )

        assertEquals("We ship today.", result.utterances[0].displayText)
        assertEquals("Ana will call.", result.utterances[1].displayText)
        assertEquals(2, result.repaired)
        assertEquals(0, result.rejectedChunks)
    }

    @Test
    fun `a rewritten word is rejected and the original is kept`() = runTest {
        val generator = ScriptedTextGenerator {
            ScriptedTextGenerator.answer("We ship tomorrow.")
        }
        val result = BatchTextCleaner(generator).clean(listOf(utterance("u1", "we ship today")))

        assertEquals("we ship today", result.utterances[0].displayText)
        assertEquals(0, result.repaired)
        assertEquals(1, result.rejectedChunks)
        assertEquals(CleanupStatus.FAILED, result.utterances[0].cleanupStatus)
    }

    @Test
    fun `a line count mismatch is rejected rather than guessed`() = runTest {
        val generator = ScriptedTextGenerator {
            ScriptedTextGenerator.answer("We ship today.")
        }
        val result = BatchTextCleaner(generator).clean(
            listOf(utterance("u1", "we ship today"), utterance("u2", "ana will call"))
        )

        assertEquals(0, result.repaired)
        assertEquals(1, result.rejectedChunks)
        assertTrue(result.utterances.all { it.cleaned == null })
    }

    @Test
    fun `a failed generation keeps every original line`() = runTest {
        val generator = ScriptedTextGenerator { throw IllegalStateException("model not loaded") }
        val result = BatchTextCleaner(generator).clean(listOf(utterance("u1", "we ship today")))

        assertEquals("we ship today", result.utterances[0].displayText)
        assertEquals(CleanupStatus.FAILED, result.utterances[0].cleanupStatus)
        assertFalse(result.cancelled)
    }

    @Test
    fun `an incomplete generation is not trusted`() = runTest {
        val generator = ScriptedTextGenerator {
            ScriptedTextGenerator.answer("We ship today.", complete = false)
        }
        val result = BatchTextCleaner(generator).clean(listOf(utterance("u1", "we ship today")))

        assertEquals(0, result.repaired)
        assertEquals("we ship today", result.utterances[0].displayText)
    }

    @Test
    fun `long transcripts are chunked with progress and reassembled in order`() = runTest {
        val generator = ScriptedTextGenerator { request ->
            val lines = request.prompt.lines().filter { it.isNotBlank() }
            ScriptedTextGenerator.answer(lines.joinToString("\n") { "${it.trimEnd()}." })
        }
        val rows = (1..20).map { utterance("u$it", "line number $it") }
        val result = BatchTextCleaner(generator, maxChunkChars = 80).clean(rows)

        assertTrue(generator.requests.size > 1)
        assertEquals(rows.map { it.id }, result.utterances.map { it.id })
        assertEquals(rows.map { "line number ${rows.indexOf(it) + 1}." }, result.utterances.map { it.displayText })
    }

    @Test
    fun `cancellation returns the originals and reports itself`() = runTest {
        val generator = ScriptedTextGenerator { ScriptedTextGenerator.answer("We ship today.") }
        val result = BatchTextCleaner(generator).clean(
            listOf(utterance("u1", "we ship today")),
            shouldCancel = { true }
        )

        assertTrue(result.cancelled)
        assertEquals(0, generator.requests.size)
        assertEquals("we ship today", result.utterances[0].displayText)
    }

    private fun utterance(id: String, text: String): Utterance = Utterance(
        id = id,
        sessionId = "s1",
        stream = Stream.ME,
        speaker = SpeakerLabel.You,
        text = text,
        startMs = 0,
        endMs = 1_000
    )
}
