package com.kiku.pipeline.query

import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactCardTest {
    private val name = "Support / tier 1.md#4"
    private val claim = "The support contract covers 50 agents."
    private val quote = "The support contract covers 20 agents."
    private val request = QueryRequest(QueryIntent.PUSHBACK, claimUtteranceId = "t", transcriptWindow = listOf("t"))
    private val source = object : Retriever {
        override suspend fun retrieve(query: String, limit: Int, minScore: Double) = listOf(
            Evidence("This meeting", "0:00", claim, 1.0, "turn-1"),
            Evidence("tier 1.md", "Subscription", quote, 0.8, name)
        )
    }
    private val access = object : TranscriptAccess {
        override fun byIds(ids: List<String>) = listOf(
            Utterance("t", "session", Stream.THEM, SpeakerLabel.Them, claim, startMs = 0, endMs = 1_000)
        )
    }

    private suspend fun checkClaim(gate: String, answer: String, complete: Boolean = true): QueryOutcome {
        val model = ScriptedTextGenerator {
            val scoring = it.prompt.startsWith("TRIGGER:")
            ScriptedTextGenerator.answer(if (scoring) gate else answer, complete = scoring || complete)
        }
        val engine = GroundedQueryEngine(source, model, transcript = access,
            budget = QueryBudget(localDecoding = true), gateScorer = LlmGateScorer(model, constrained = true))
        val result = engine.query(request, QueryContext(perspective = Perspective.THEIR_CLAIM))
        assertTrue(model.requests.all { it.greedy && it.grammar.isNotEmpty() && name !in it.prompt })
        return result
    }

    private fun ratings(contradiction: String) =
        "Relevant: Yes\nHelpful: Yes\nTimely: Yes\nNew: Yes\nContradiction: $contradiction"

    @Test fun `two independent bounded decisions select only a supplied quote with its real ID`() = runTest {
        val result = checkClaim(ratings("Yes"), "1")
        assertTrue(result.toString(), result is QueryOutcome.Answered)
        val card = (result as QueryOutcome.Answered).result
        assertEquals(listOf(name), card.citedChunkIds)
        assertEquals(quote, card.text)
    }

    @Test fun `weak incomplete or unconfirmed contradictions never show`() = runTest {
        val yes = ratings("Yes")
        val failures = listOf(ratings("No"), yes.substringBefore("\nContradiction"),
            yes.replace("Helpful: Yes", "Helpful: No"), "$yes extra")
        for (scores in failures) {
            assertTrue(checkClaim(scores, "1") is QueryOutcome.Suppressed)
        }
        for (id in listOf("0", "2", "1 other")) {
            assertTrue(checkClaim(yes, id) is QueryOutcome.Insufficient)
        }
        assertTrue(checkClaim(yes, "1", complete = false) is QueryOutcome.Insufficient)
    }
}
