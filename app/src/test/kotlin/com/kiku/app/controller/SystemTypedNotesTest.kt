package com.kiku.app.controller

import com.kiku.ml.text.GrammarSupport
import com.kiku.ml.text.SummaryChunk
import com.kiku.ml.text.SystemSummarizer
import com.kiku.ml.text.SystemSummary
import com.kiku.ml.text.TextCapabilities
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesParser
import com.kiku.pipeline.notes.ParsedNotes
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.test.runTest
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.TextGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTypedNotesTest {

    private class FakeSummarizer : SystemSummarizer {
        override val summaryRung: String = SystemSummary.MLKIT_SUMMARY_RUNG
        override val capabilities = TextCapabilities(
            grammar = GrammarSupport.NONE,
            systemPrompt = false,
            streaming = false,
            typedSummary = true
        )
        var received: SummaryChunk? = null

        override suspend fun summarize(chunk: SummaryChunk, deadlineMs: Long): SystemSummary {
            received = chunk
            return SystemSummary(
                text = "The floor is 40 seats.",
                citedUtteranceIds = chunk.utteranceIds,
                providerId = "fake-system",
                rung = summaryRung,
                durationMs = 4
            )
        }

        override fun close() = Unit
    }


    @Test
    fun `gateway notes adapter never sends a grammar the endpoint may ignore`() = runTest {
        var seenGrammar: String? = null
        val inner = object : TextGenerator {
            override val providerId = "gateway:local"
            override suspend fun generate(request: GenerationRequest): GeneratedText {
                seenGrammar = request.grammar
                return GeneratedText("Summary\tFACT\tt\tu1\t\t", providerId, 0, 1)
            }
            override fun close() = Unit
        }

        PromptTypedNotes(inner).generate(GenerationRequest("system", "prompt", grammar = "root ::= x"))

        assertEquals("", seenGrammar)
    }

    @Test
    fun `turns a typed system summary into a cited FACT line`() = runTest {
        val summarizer = FakeSummarizer()
        val generated = SystemTypedNotes(summarizer).generate(
            GenerationRequest(
                system = "Cite only these utterance ids: u1,u2\nAction owners must be one of: You,Ana",
                prompt = "TRANSCRIPT:\n" +
                    "[u1] Ana: We need the 40 seat tier.\n" +
                    "[u2] You: Agreed, for the renewal.\n\n" +
                    "Generate the cited note lines:",
                grammar = "root ::= anything",
                maxTokens = 700,
                deadlineMs = 1_000
            )
        )

        assertEquals("fake-system", generated.providerId)
        assertTrue(generated.text.startsWith("Summary\tFACT\t"))
        assertEquals(listOf("u1", "u2"), summarizer.received?.utteranceIds)
        assertTrue(summarizer.received?.text.orEmpty().contains("We need the 40 seat tier."))
        val parsed = NotesParser.parse(
            generated.text,
            NoteTemplates.generic,
            mapOf("u1" to 0L, "u2" to 1_000L),
            listOf("Ana")
        )
        assertTrue(parsed is ParsedNotes.Ok)
        val bullet = (parsed as ParsedNotes.Ok).bullets.single()
        assertEquals("Summary", (parsed.sections.single { it.heading == "Summary" }).heading)
        assertEquals(2, bullet.citations.size)
        assertTrue(parsed.actionItems.isEmpty())
    }
}
