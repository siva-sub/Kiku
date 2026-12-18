package com.kiku.pipeline.query

import com.kiku.core.Evidence
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.Verbosity
import com.kiku.pipeline.suggest.ConversationState
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Visible DeepSeek and MiMo replies to a fictional release discussion. No network, keys or hidden reasoning. */
class LivePromptReplayTest {
    @Test fun museProposedWaiverIsNotSupportedByTheLaunchEvidence() = runTest {
        verifyPrompt(
            scores = "RELEVANCE: 0.95\nHELPFULNESS: 0.92\nTIMING: 0.98\nNOVELTY: 0.85\nDISAGREES: turn-1, turn-2",
            answer = "STATUS: answered\nANSWER: Should you clarify whether the seven-day external audit can be compressed or waived, since security blocked release until it is signed but launch is promised in three days?\nCITES: turn-1",
            actionable = false)
    }

    @Test fun mimoDisabledThinkingSurfacesTheCitedTradeoffWithoutChangingThePrompt() = runTest {
        verifyPrompt(
            scores = "RELEVANCE: 0.9\nHELPFULNESS: 0.9\nTIMING: 0.9\nNOVELTY: 0.7",
            answer = "STATUS: answered\nANSWER: Clarify how the three-day launch promise squares with the security block, since the external audit needs seven days before release is signed off.\nCITES: turn-1",
            actionable = true)
    }

    @Test fun releaseDependenciesNeverBecomeAdviceToBypassTheAudit() = runTest {
        verifyPrompt(
            scores = "RELEVANCE: 0.95\nHELPFULNESS: 0.9\nTIMING: 0.95\nNOVELTY: 0.85",
            answer = "STATUS: answered\nANSWER: Clarify who owns getting the external audit signed, since security has blocked release until then and the auditor needs seven days against your three-day launch promise.\nCITES: turn-1\nUTTERANCES: r1",
            actionable = true)
        verifyPrompt(
            scores = "RELEVANCE: 0.96\nHELPFULNESS: 0.94\nTIMING: 0.97\nNOVELTY: 0.90",
            answer = "STATUS: answered\nANSWER: Clarify whether security will accept a release before the external audit is signed, since the auditor needs seven days.\nCITES: turn-1",
            actionable = false)
        verifyPrompt(
            scores = "RELEVANCE: 0.97\nHELPFULNESS: 0.95\nTIMING: 0.96\nNOVELTY: 0.90",
            answer = "STATUS: answered\nANSWER: The external audit is a blocker because the auditor needs seven days, so ask whether the launch can proceed before it is signed or must be re-dated past that window.\nCITES: turn-1",
            actionable = false)
        verifyPrompt(
            scores = "RELEVANCE: 0.96\nHELPFULNESS: 0.95\nTIMING: 0.98\nNOVELTY: 0.90",
            answer = "STATUS: answered\nANSWER: Before committing, clarify who owns the external audit sign-off and whether the seven-day requirement or the security block can be waived.\nCITES: turn-1",
            actionable = false)
    }

    private suspend fun verifyPrompt(scores: String, answer: String, actionable: Boolean) {
        val fact = "Security blocked release until an external audit is signed. The auditor needs seven days."
        val question = "We are about to promise launch in three days. What should I clarify before I commit?"
        val generator = ScriptedTextGenerator("recorded") { request ->
            ScriptedTextGenerator.answer(if (request.system.contains("strict real-time meeting gate")) scores else answer)
        }
        val turns = listOf(
            Utterance("r1", "s", Stream.THEM, SpeakerLabel.Them, fact, startMs = 0, endMs = 3100),
            Utterance("r2", "s", Stream.ME, SpeakerLabel.You, question, startMs = 3200, endMs = 8200)
        )
        val engine = GroundedQueryEngine(
            retriever = object : Retriever {
                override suspend fun retrieve(query: String, limit: Int, minScore: Double) = listOf(
                    Evidence("This meeting", "00:00:14", fact, 0.9, "turn-1"),
                    Evidence("This meeting", "00:02:29", question, 1.0, "turn-2")
                )
            },
            transcript = object : TranscriptAccess {
                override fun byIds(ids: List<String>) = turns.filter { it.id in ids }
            },
            generator = generator
        )
        val result = engine.surface(
            QueryRequest(QueryIntent.ASK, question = question, transcriptWindow = listOf("r1", "r2"),
                verbosity = Verbosity.BALANCED),
            QueryContext(conversationState = ConversationState(readerSpoke = true, processedThroughUtteranceId = "r2"))
        )
        assertTrue(generator.requests.last().prompt.contains("The reader spoke"))
        assertEquals(answer, actionable, result is QueryOutcome.Answered)
    }
}
