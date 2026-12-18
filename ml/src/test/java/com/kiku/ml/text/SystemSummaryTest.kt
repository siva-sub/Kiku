package com.kiku.ml.text

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemSummaryTest {
    @Test
    fun chunkKeepsTheSuppliedCitationIdsInOrder() {
        val chunk = SummaryChunk("Ana asked for the 40-seat tier.", listOf("u1", "u2"))
        assertEquals(listOf("u1", "u2"), chunk.utteranceIds)
    }

    @Test(expected = IllegalArgumentException::class)
    fun chunkWithoutUtteranceIdsIsRejected() {
        SummaryChunk("text", emptyList())
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateUtteranceIdsAreRejectedRatherThanDoubleCited() {
        SummaryChunk("text", listOf("u1", "u1"))
    }

    @Test
    fun systemSummaryNamesTheRungAndSummarySection() {
        val summary =
            SystemSummary(
                text = "Ana asked for 40 seats.",
                citedUtteranceIds = listOf("u1"),
                providerId = MlKitTextGenerator.PROVIDER_ID,
                rung = SystemSummary.MLKIT_SUMMARY_RUNG,
                durationMs = 12,
            )
        assertEquals("mlkit-summary", summary.rung)
        assertEquals("Summary", summary.section)
        assertEquals("FACT", summary.bulletKind)
    }

    @Test
    fun capabilityDeclarationsDoNotOverclaimGrammar() {
        val system = TextCapabilities(GrammarSupport.NONE, systemPrompt = true, streaming = false, typedSummary = true)
        val local = TextCapabilities(GrammarSupport.GBNF, systemPrompt = true, streaming = true, typedSummary = false)
        assertEquals(GrammarSupport.NONE, system.grammar)
        assertEquals(GrammarSupport.GBNF, local.grammar)
    }
}
