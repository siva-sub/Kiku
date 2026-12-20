package com.kiku.pipeline.suggest

import com.kiku.core.CleanupStatus
import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.SuggestionDecision
import com.kiku.core.SuggestionFeedback
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ProviderId
import com.kiku.pipeline.query.GroundedQueryEngine
import com.kiku.pipeline.query.QueryIntent
import com.kiku.pipeline.query.QueryOutcome
import com.kiku.pipeline.query.QueryRequest
import com.kiku.pipeline.query.QueryResult
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.query.ScriptedQueryEngine
import com.kiku.pipeline.query.TranscriptAccess
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0008/0023/0026: trigger to perspective to query to cooldown, with every decision logged. */
class LiveSuggestionEngineTest {

    private var now = 10_000L
    private val evidence = listOf(Evidence("pricing.md", "Pricing > Tiers", "Enterprise starts at 40 seats.", 0.9, "c1"))
    private val query = ScriptedQueryEngine { answered("Enterprise starts at 40 seats.") }
    private val engine = LiveSuggestionEngine(query = query, clock = { now })

    @Test fun openQuestionsAndBlockersSurfaceWithoutAnEnrolledOwnerWhileFactsStayRecall() = runTest {
        val open = listOf(
            "so what do we do now", "do we proceed with this change", "这个问题怎么解决",
            "whats our next step", "which one", "what do we need to clarify before we commit",
            "Should we approve the renewal?", "what do you think about the deadline",
            "how do we handle the delay", "we cannot ship until the audit is done",
            "现在怎么办", "macam mana kita boleh teruskan", "அடுத்து என்ன செய்யலாம்"
        )
        val facts = listOf("who owns the audit", "what did we agree last time", "how much is the renewal",
            "can we confirm the original date", "what was the date we agreed on",
            "我们什么时候提交", "bila kita perlu hantar laporan ini", "இதை யார் செய்வது")
        for (stream in listOf(Stream.ME, Stream.THEM)) {
            for (text in open + facts) {
                val result = LiveSuggestionEngine(query).onUtterance(utterance("u1", stream, text))
                val kind = (result as? SuggestionOutcome.Answered)?.suggestion?.kind
                assertEquals(text, if (text in open) SuggestionKind.SURFACE else SuggestionKind.RECALL, kind)
            }
        }
    }

    @Test
    fun `ordinary conversation makes no query`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "we moved the meeting to the afternoon"))
        assertEquals(SuggestionOutcome.NoTrigger, outcome)
        assertTrue(query.requests.isEmpty())
        assertEquals(0L, engine.metrics().triggered)
    }

    @Test
    fun `a question becomes a recall with a transcript citation`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "what did they say about SSO?")) as
            SuggestionOutcome.Answered
        assertEquals(QueryIntent.RECALL, query.requests.single().intent)
        assertEquals(SuggestionKind.RECALL, outcome.suggestion.kind)
        assertEquals("u1", outcome.suggestion.subjectUtteranceId)
        assertEquals(Perspective.AMBIENT, outcome.suggestion.perspective)
        assertEquals(1L, engine.metrics().shown)
        assertEquals(1, engine.decisions().size)
    }

    @Test
    fun `their claim becomes a pushback`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "I think the renewal is too expensive"))
            as SuggestionOutcome.Answered
        assertEquals(QueryIntent.PUSHBACK, query.requests.single().intent)
        assertEquals("u1", query.requests.single().claimUtteranceId)
        assertEquals(SuggestionKind.PUSHBACK, outcome.suggestion.kind)
        assertEquals(Perspective.THEIR_CLAIM, outcome.suggestion.perspective)
    }

    @Test
    fun `my claim becomes a pushback whose perspective carries the bonus`() = runTest {
        val outcome = engine.onUtterance(
            utterance("u1", Stream.ME, "I think the renewal is too expensive"), OwnerMatch.Owner(0.99)
        ) as SuggestionOutcome.Answered
        assertEquals(SuggestionKind.PUSHBACK, outcome.suggestion.kind)
        assertEquals(Perspective.MY_CLAIM, outcome.suggestion.perspective)
        assertEquals(Perspective.MY_CLAIM, engine.context().perspective)
    }

    @Test
    fun `the verified reader asking a question receives a next move, not a request to repeat it`() = runTest {
        val outcome = engine.onUtterance(
            utterance("u1", Stream.ME, "Should we approve the renewal?"), OwnerMatch.Owner(0.99)
        ) as SuggestionOutcome.Answered
        assertEquals(SuggestionKind.SURFACE, outcome.suggestion.kind)
    }

    @Test
    fun `a topic becomes a surface talking point`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "the customer renewal is moving"))
            as SuggestionOutcome.Answered
        assertEquals(QueryIntent.RECALL, query.requests.single().intent)
        assertEquals(SuggestionKind.SURFACE, outcome.suggestion.kind)
    }

    @Test
    fun `a live statement can prompt a cited next question without a reader request`() = runTest {
        val turn = utterance("u1", Stream.THEM, "The customer wants to renew 25 enterprise seats today.")
        val question = "How can we meet the 40-seat minimum for this renewal?"
        val generator = ScriptedTextGenerator { request ->
            if (request.prompt.startsWith("TRIGGER: SURFACE")) {
                ScriptedTextGenerator.answer("RELEVANCE: 0.9\nHELPFULNESS: 0.9\nTIMING: 0.9\nNOVELTY: 0.9")
            } else {
                ScriptedTextGenerator.answer("STATUS: answered\nANSWER: $question\nCITES: c1")
            }
        }

        val outcome = groundedLive(turn, generator).onUtterance(turn) as SuggestionOutcome.Answered

        assertEquals(SuggestionKind.SURFACE, outcome.suggestion.kind)
        assertEquals(question, outcome.suggestion.text)
        assertEquals(evidence, outcome.suggestion.evidence)
        assertEquals(2, generator.requests.size)
        val (gate, answer) = generator.requests
        assertTrue(gate.system.contains("without a question"))
        assertTrue(gate.prompt.contains(turn.displayText))
        assertTrue(answer.prompt.contains("[c1]"))
        assertTrue(answer.prompt.contains("[u1]"))
        assertTrue(answer.system.contains("one short follow-up question"))
        assertTrue(answer.system.contains("one concrete next action"))
        assertTrue(answer.system.contains("cite every premise"))
        assertTrue(answer.system.contains("STATUS: insufficient"))
    }

    @Test
    fun `a settled topic with low timing stops at the gate despite matching evidence`() = runTest {
        val turn = utterance("u1", Stream.THEM, "The customer signed the 40-seat enterprise renewal.")
        val generator = ScriptedTextGenerator {
            ScriptedTextGenerator.answer("RELEVANCE: 0.9\nHELPFULNESS: 0.9\nTIMING: 0.1\nNOVELTY: 0.9")
        }

        val outcome = groundedLive(turn, generator).onUtterance(turn) as SuggestionOutcome.Suppressed

        assertTrue(outcome.decision.reason.contains("timing"))
        assertTrue(generator.requests.single().system.contains("settled"))
    }

    @Test
    fun `the real engine receives the coordinator's perspective`() = runTest {
        val generator = ScriptedTextGenerator("fake") { request: GenerationRequest ->
            if (request.system.contains("strict real-time meeting gate")) {
                ScriptedTextGenerator.answer(
                    "RELEVANCE\t0.58\nHELPFULNESS\t0.58\nTIMING\t0.58\nNOVELTY\t0.58\nDISAGREES\tc1"
                )
            } else {
                ScriptedTextGenerator.answer(
                    "STATUS\tanswered\nANSWER\tThe doc says 25 seats.\nCITES\tc1\nDISAGREES\tc1"
                )
            }
        }
        val claim = utterance("u1", Stream.ME, "I think the renewal is too expensive")
        val live = groundedLive(claim, generator)
        val outcome = live.onUtterance(claim, OwnerMatch.Owner(0.99))
        assertTrue(generator.requests.single().prompt.contains("The reader spoke"))
        assertTrue(outcome is SuggestionOutcome.Suppressed)
        assertTrue((outcome as SuggestionOutcome.Suppressed).decision.reason.contains("weakest axis"))
    }

    @Test
    fun `a decision statement becomes a surface, not a recall`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.ME, "let's go with the 40-seat tier"))
            as SuggestionOutcome.Answered
        assertEquals(SuggestionKind.SURFACE, outcome.suggestion.kind)
        assertEquals(QueryIntent.RECALL, query.requests.single().intent)
    }

    @Test
    fun `a question addressed to the owner is not a pushback`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "can you send the pricing deck?"))
            as SuggestionOutcome.Answered
        assertEquals(Perspective.ADDRESSED_TO_ME, outcome.suggestion.perspective)
        assertEquals(SuggestionKind.RECALL, outcome.suggestion.kind)
    }

    @Test
    fun `per angle cooldown suppresses an immediate repeat`() = runTest {
        val first = engine.onUtterance(utterance("u1", Stream.THEM, "I think the renewal is too expensive"))
        assertTrue(first is SuggestionOutcome.Answered)
        now += 1_000
        val second = engine.onUtterance(utterance("u2", Stream.THEM, "I think the renewal is expensive"))
        assertTrue(second is SuggestionOutcome.Suppressed)
        assertTrue((second as SuggestionOutcome.Suppressed).decision.reason.contains("cooldown"))
        assertEquals(1L, engine.metrics().shown)
        assertEquals(1L, engine.metrics().suppressed)
    }

    @Test
    fun `a fresh angle in the same perspective is not blocked`() = runTest {
        engine.onUtterance(utterance("u1", Stream.THEM, "I think the renewal is too expensive"))
        query.respondWith { answered("The pricing floor is 40 seats.") }
        now += 1_000
        val fresh = engine.onUtterance(utterance("u2", Stream.THEM, "I think the pricing floor changed"))
        assertTrue(fresh is SuggestionOutcome.Answered)
    }

    @Test
    fun `not helpful raises that source's threshold and is recorded`() = runTest {
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "I think the renewal is too expensive"))
            as SuggestionOutcome.Answered
        engine.feedback(outcome.suggestion.id, SuggestionFeedback.NOT_HELPFUL)

        assertEquals(1, engine.feedbackRecords().size)
        assertEquals("pricing.md", engine.feedbackRecords().first().sourceFile)
        assertEquals(0.10, engine.feedbackRecords().first().bonusAfter, 0.0001)
    }

    @Test
    fun `ASK bypasses cooldown and does not create a suggestion decision`() = runTest {
        engine.onUtterance(utterance("u1", Stream.THEM, "I think the renewal is too expensive"))
        val decisionsBefore = engine.decisions().size
        val outcome = engine.ask("what is the seat floor?", listOf("u1"))
        assertTrue(outcome is QueryOutcome.Answered)
        assertEquals(decisionsBefore, engine.decisions().size)
        assertEquals(QueryIntent.ASK, query.requests.last().intent)
    }

    @Test
    fun `a suppressed gate outcome is logged with its reason`() = runTest {
        query.respondWith { QueryOutcome.Suppressed(decision(shouldSurface = false, reason = "weakest axis timing")) }
        val outcome = engine.onUtterance(utterance("u1", Stream.THEM, "I think the renewal is too expensive"))
        assertTrue(outcome is SuggestionOutcome.Suppressed)
        assertEquals(1, engine.decisions().size)
        assertEquals("weakest axis timing", engine.decisions().first().decision.reason)
    }

    @Test
    fun `timeout and unavailable are counted separately`() = runTest {
        query.respondWith { QueryOutcome.TimedOut(6_000, ProviderId("fake")) }
        engine.onUtterance(utterance("u1", Stream.THEM, "should we renew?"))
        query.respondWith { QueryOutcome.Unavailable("no model") }
        engine.onUtterance(utterance("u2", Stream.THEM, "should we renew now?"))
        assertEquals(1L, engine.metrics().timedOut)
        assertEquals(1L, engine.metrics().unavailable)
    }

    private fun groundedLive(turn: Utterance, generator: ScriptedTextGenerator) = LiveSuggestionEngine(
        query = GroundedQueryEngine(
            retriever = object : Retriever {
                override suspend fun retrieve(query: String, limit: Int, minScore: Double) = evidence
            },
            generator = generator,
            transcript = object : TranscriptAccess {
                override fun byIds(ids: List<String>) = listOf(turn).filter { it.id in ids }
            }
        ),
        clock = { now }
    )

    private fun answered(text: String): QueryOutcome.Answered = QueryOutcome.Answered(
        QueryResult(
            text = text,
            evidence = evidence,
            providerId = ProviderId("fake"),
            latencyMs = 4,
            gate = decision(shouldSurface = true, reason = "all axes above threshold"),
            citedUtteranceIds = listOf("u1"),
            citedChunkIds = listOf("c1")
        )
    )

    private fun decision(shouldSurface: Boolean, reason: String) = SuggestionDecision(
        shouldSurface = shouldSurface,
        relevance = 0.9,
        helpfulness = 0.9,
        timing = 0.9,
        novelty = 0.9,
        reason = reason,
        trigger = TriggerKind.CLAIM
    )

    private fun utterance(id: String, stream: Stream, text: String) = Utterance(
        id = id,
        sessionId = "s1",
        stream = stream,
        speaker = if (stream == Stream.ME) SpeakerLabel.You else SpeakerLabel.Them,
        text = text,
        cleanupStatus = CleanupStatus.PENDING,
        startMs = 0,
        endMs = 1_000
    )
}
