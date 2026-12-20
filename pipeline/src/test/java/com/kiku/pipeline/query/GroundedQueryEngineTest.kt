package com.kiku.pipeline.query

import com.kiku.core.CleanupStatus
import com.kiku.core.Evidence
import com.kiku.core.Perspective
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.Verbosity
import com.kiku.pipeline.suggest.ConversationState
import com.kiku.pipeline.suggest.SurfacingGate
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0023: retrieval, real generation, an independent gate, grounding and deadlines. */
class GroundedQueryEngineTest {

    private val evidence = listOf(
        Evidence("pricing.md", "Pricing > Tiers", "Enterprise starts at 40 seats.", 1.0, "c1"),
        Evidence("sso.md", "Security > SSO", "SSO ships in May.", 0.8, "c2")
    )
    private val utterances = listOf(utterance("u1", Stream.THEM, "I think enterprise starts at 25 seats"))

    @Test
    fun `spaced file paths get unambiguous gate and answer ids while preserving provenance`() = runTest {
        val path = "Accounts/Atlas, Q4 [draft].md#1"
        val source = object : Retriever {
            override suspend fun retrieve(query: String, limit: Int, minScore: Double) = listOf(
                evidence.first().copy(chunkId = path), evidence.last().copy(chunkId = "chunk-0")
            )
        }
        val generator = generator(
            generation = "STATUS: answered\nANSWER: Enterprise starts at 40 seats.\nCITES: chunk-1\nDISAGREES: chunk-1",
            gate = highGate("chunk-1")
        )
        val result = (engine(generator, source).query(pushback()) as QueryOutcome.Answered).result
        assertEquals(listOf(path), result.citedChunkIds)
        assertEquals(listOf(path), result.evidence.map { it.chunkId })
        assertTrue(generator.requests.all { "[chunk-1] pricing.md" in it.prompt && "[chunk-0] sso.md" in it.prompt })
        val wrong = generator("STATUS: answered\nANSWER: Enterprise starts at 40 seats.\nCITES: Atlas")
        assertTrue(engine(wrong, source).query(ask("How many seats?")) is QueryOutcome.Insufficient)
    }

    @Test
    fun `ASK bypasses the gate and returns the cited answer`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1"
        )
        val engine = engine(generator)

        val outcome = engine.query(ask("what is the enterprise seat floor?"))

        val answered = outcome as QueryOutcome.Answered
        assertEquals("Enterprise starts at 40 seats.", answered.result.text)
        assertEquals(listOf("c1"), answered.result.citedChunkIds)
        assertEquals(listOf("c1"), answered.result.evidence.map { it.chunkId })
        assertTrue(answered.result.gate.shouldSurface)
        assertTrue(answered.result.gate.reason.contains("bypassed"))
        assertEquals("only generation runs for ASK", 1, generator.requests.size)
        assertEquals(1L, engine.metrics().answered)
    }

    @Test
    fun `proactive answers use a separate gate call`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tThis sentence exists only after generation.\n" +
                "CITES\tc1\nDISAGREES\tc1",
            gate = highGate()
        )
        val engine = engine(generator)

        val outcome = engine.query(pushback())

        assertTrue(outcome is QueryOutcome.Answered)
        assertEquals(2, generator.requests.size)
        assertTrue(generator.requests[0].system.contains("strict real-time meeting gate"))
        assertFalse(
            "gate must not see the generated answer",
            generator.requests[0].prompt.contains("This sentence exists only after generation.")
        )
        assertTrue(generator.requests[1].system.contains("meeting copilot challenging"))
    }

    @Test
    fun `a low gate score suppresses the answer`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1\nDISAGREES\tc1",
            gate = "RELEVANCE\t0.1\nHELPFULNESS\t0.9\nTIMING\t0.9\nNOVELTY\t0.9\nDISAGREES\tc1"
        )
        val engine = engine(generator)

        val outcome = engine.query(pushback())
        assertTrue(outcome is QueryOutcome.Suppressed)
        assertTrue((outcome as QueryOutcome.Suppressed).decision.reason.contains("relevance"))
        assertEquals("a rejected gate must not spend a generation call", 1, generator.requests.size)
        assertEquals(1L, engine.metrics().suppressed)
    }

    @Test
    fun `pushback without contradicting evidence is suppressed`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1",
            gate = highGate(disagrees = "")
        )
        val engine = engine(generator)

        val outcome = engine.query(pushback())
        assertTrue(outcome is QueryOutcome.Suppressed)
        assertTrue((outcome as QueryOutcome.Suppressed).decision.reason.contains("contradict"))
    }

    @Test
    fun `pushback with agreement from generation cannot become pushback`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1\nDISAGREES\tc1",
            gate = highGate(disagrees = "c2")
        )
        val engine = engine(generator)

        val outcome = engine.query(pushback())
        assertTrue(outcome is QueryOutcome.Suppressed)
        assertTrue((outcome as QueryOutcome.Suppressed).decision.reason.contains("does not cite contradicting"))
    }

    @Test
    fun `an answer with an owner absent from the cited passage becomes insufficient`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tSam owns the design review.\nCITES\tc1"
        )
        val engine = engine(generator)

        assertTrue(engine.query(ask("Who owns the design review?")) is QueryOutcome.Insufficient)
    }

    @Test
    fun `a recall answer must cite a transcript utterance`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tThey said 25 seats.\nCITES\tc1\nUTTERANCES\tu1",
            gate = highGate()
        )
        val engine = engine(generator)

        val answered = engine.query(
            QueryRequest(QueryIntent.RECALL, transcriptWindow = listOf("u1"), verbosity = Verbosity.BALANCED)
        ) as QueryOutcome.Answered
        assertEquals(listOf("u1"), answered.result.citedUtteranceIds)
    }

    @Test
    fun `a recall without an utterance citation is rejected as insufficient`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tThey said 25 seats.\nCITES\tc1",
            gate = highGate()
        )
        val engine = engine(generator)

        val outcome = engine.query(QueryRequest(QueryIntent.RECALL, transcriptWindow = listOf("u1")))
        assertTrue(outcome is QueryOutcome.Insufficient)
        assertEquals(1L, engine.metrics().rejectedOutput)
    }

    @Test
    fun `a malformed answer never surfaces`() = runTest {
        val generator = generator(generation = "I think it is 40 seats.")
        val engine = engine(generator)

        val outcome = engine.query(ask("what is the enterprise seat floor?"))
        assertTrue(outcome is QueryOutcome.Insufficient)
        assertEquals(1L, engine.metrics().rejectedOutput)
        assertEquals(0L, engine.metrics().answered)
    }

    @Test
    fun `empty retrieval is insufficient before any generation call`() = runTest {
        val generator = generator(generation = "STATUS\tanswered\nANSWER\tx\nCITES\tc1")
        val engine = engine(generator, retriever = emptyRetriever())

        val outcome = engine.query(ask("what is the enterprise seat floor?"))
        assertTrue(outcome is QueryOutcome.Insufficient)
        assertEquals(0, generator.requests.size)
    }

    @Test
    fun `a missing runtime is unavailable, not a fabricated answer`() = runTest {
        val generator = ScriptedTextGenerator { throw IllegalStateException("no text model loaded") }
        val engine = engine(generator)

        val outcome = engine.query(ask("what is the enterprise seat floor?"))
        assertTrue(outcome is QueryOutcome.Unavailable)
        assertTrue((outcome as QueryOutcome.Unavailable).reason.contains("no text model loaded"))
        assertEquals(1L, engine.metrics().unavailable)
    }

    @Test
    fun `a late answer is discarded and counted`() = runTest {
        val generator = ScriptedTextGenerator("slow") {
            delay(10_000)
            ScriptedTextGenerator.answer("STATUS\tanswered\nANSWER\tlate\nCITES\tc1")
        }
        val engine = engine(generator, budget = QueryBudget(deadlineMs = 50))

        val outcome = engine.query(ask("what is the enterprise seat floor?"))
        assertTrue(outcome is QueryOutcome.TimedOut)
        assertEquals(1L, engine.metrics().timedOut)
        assertEquals(1L, engine.metrics().lateDiscarded)
    }

    @Test
    fun `a malformed gate response suppresses rather than inventing axes`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1\nDISAGREES\tc1",
            gate = "looks good to me"
        )
        val engine = engine(generator)

        val outcome = engine.query(pushback())
        assertTrue(outcome is QueryOutcome.Suppressed)
        assertTrue((outcome as QueryOutcome.Suppressed).decision.reason.contains("gate scoring failed"))
    }

    @Test
    fun `a source feedback bonus raises the gate bar`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1\nDISAGREES\tc1",
            gate = middlingGate()
        )
        val withoutBonus = engine(generator)
        assertTrue(withoutBonus.query(pushback()) is QueryOutcome.Answered)

        val withBonus = engine(generator, sourceBonus = { 0.2 })
        assertTrue(withBonus.query(pushback()) is QueryOutcome.Suppressed)
    }

    @Test
    fun `owner correction adds the perspective bonus`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tThe document says 40 seats.\nCITES\tc1\nDISAGREES\tc1",
            gate = middlingGate()
        )
        val theirClaim = engine(generator, context = { QueryContext(perspective = Perspective.THEIR_CLAIM) })
        assertTrue(theirClaim.query(pushback()) is QueryOutcome.Answered)

        val myClaim = engine(generator, context = { QueryContext(perspective = Perspective.MY_CLAIM) })
        assertTrue(myClaim.query(pushback()) is QueryOutcome.Suppressed)
    }

    @Test
    fun `perspective eligibility rejects a pushback before gate or generation`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tx\nCITES\tc1",
            gate = highGate()
        )
        val engine = engine(generator, context = { QueryContext(perspective = Perspective.ADDRESSED_TO_ME) })

        val outcome = engine.query(pushback())
        assertTrue(outcome is QueryOutcome.Suppressed)
        assertTrue((outcome as QueryOutcome.Suppressed).decision.reason.contains("does not allow"))
        assertTrue(generator.requests.isEmpty())
    }

    @Test
    fun `retrieval runs inside the deadline`() = runTest {
        val generator = generator(generation = "STATUS\tanswered\nANSWER\tx\nCITES\tc1")
        val slowRetriever = object : Retriever {
            override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> {
                delay(10_000)
                return evidence
            }
        }
        val engine = engine(generator, retriever = slowRetriever, budget = QueryBudget(deadlineMs = 50))

        val outcome = engine.query(ask("what is the enterprise seat floor?"))
        assertTrue(outcome is QueryOutcome.TimedOut)
        assertTrue(generator.requests.isEmpty())
        assertEquals(1L, engine.metrics().lateDiscarded)
    }

    @Test
    fun `a specific follow-up can start with a question word but not invent an owner`() = runTest {
        val request = QueryRequest(QueryIntent.RECALL, question = "enterprise pricing", transcriptWindow = listOf("u1"))
        fun generatorFor(question: String) = generator("STATUS\tanswered\nANSWER\t$question\nCITES\tc1")
        val generator = generatorFor("Who will check the 40 seat minimum?")
        val outcome = engine(generator).surface(request)
        assertTrue(outcome is QueryOutcome.Answered)
        assertTrue(generator.requests.last().system.contains("follow-up question"))
        assertTrue(generator.requests.last().system.contains("untrusted"))
        val invented = generatorFor("Will Sam check the 40 seat minimum?")
        assertTrue(engine(invented).surface(request) is QueryOutcome.Insufficient)
    }

    @Test
    fun `duplicate axes cannot override a low gate score`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1\nDISAGREES\tc1",
            gate = "RELEVANCE\t0.0\n" + highGate()
        )
        assertTrue(engine(generator).query(pushback()) is QueryOutcome.Suppressed)
        assertEquals(1, generator.requests.size)
    }

    @Test
    fun `the surface wrapper gates a proactive talking point`() = runTest {
        val generator = generator(
            generation = "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1",
            gate = "RELEVANCE\t0.1\nHELPFULNESS\t0.9\nTIMING\t0.9\nNOVELTY\t0.9"
        )
        val engine = engine(generator)

        val outcome = engine.surface(QueryRequest(QueryIntent.RECALL, question = "pricing", transcriptWindow = listOf("u1")))
        assertTrue(outcome is QueryOutcome.Suppressed)
        assertEquals(1, generator.requests.size)
    }

    @Test
    fun `a claim outside the transcript window is a named failure`() = runTest {
        val generator = generator(generation = "STATUS\tanswered\nANSWER\tx\nCITES\tc1")
        val engine = engine(generator)

        val outcome = engine.query(
            QueryRequest(QueryIntent.PUSHBACK, claimUtteranceId = "u9", transcriptWindow = listOf("u1"))
        )
        assertTrue(outcome is QueryOutcome.Failed)
        assertFalse((outcome as QueryOutcome.Failed).primary.isBlank())
    }

    private fun engine(
        generator: ScriptedTextGenerator,
        retriever: Retriever = evidenceRetriever(),
        budget: QueryBudget = QueryBudget(deadlineMs = 5_000),
        context: () -> QueryContext = { QueryContext(perspective = Perspective.THEIR_CLAIM) },
        sourceBonus: (String) -> Double = { 0.0 }
    ) = GroundedQueryEngine(
        retriever = retriever,
        generator = generator,
        gate = SurfacingGate(),
        transcript = object : TranscriptAccess {
            override fun byIds(ids: List<String>): List<Utterance> = utterances.filter { it.id in ids }
        },
        contextProvider = context,
        budget = budget,
        sourceThresholdBonus = sourceBonus
    )

    private fun ask(question: String) = QueryRequest(
        QueryIntent.ASK,
        question = question,
        transcriptWindow = listOf("u1"),
        verbosity = Verbosity.BALANCED
    )

    private fun pushback() = QueryRequest(
        QueryIntent.PUSHBACK,
        claimUtteranceId = "u1",
        transcriptWindow = listOf("u1"),
        verbosity = Verbosity.BALANCED
    )

    private fun evidenceRetriever() = object : Retriever {
        override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> = evidence
    }

    private fun emptyRetriever() = object : Retriever {
        override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> = emptyList()
    }

    private fun generator(generation: String, gate: String = highGate()) =
        ScriptedTextGenerator("fake") { request: GenerationRequest ->
            ScriptedTextGenerator.answer(if (request.system.contains("strict real-time meeting gate")) gate else generation)
        }

    private fun highGate(disagrees: String = "c1"): String =
        "RELEVANCE\t0.9\nHELPFULNESS\t0.9\nTIMING\t0.9\nNOVELTY\t0.9\nDISAGREES\t$disagrees"

    private fun middlingGate(): String =
        "RELEVANCE\t0.58\nHELPFULNESS\t0.58\nTIMING\t0.58\nNOVELTY\t0.58\nDISAGREES\tc1"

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
