package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.SuggestionKind
import com.kiku.core.Utterance
import com.kiku.pipeline.query.GroundedQueryEngine
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.query.TranscriptAccess
import com.kiku.pipeline.retrieval.CachedDocument
import com.kiku.pipeline.retrieval.KnowledgeDocument
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.suggest.LiveSuggestionEngine
import com.kiku.pipeline.suggest.SuggestionOutcome
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextRetrievalTest {
    private val index = KnowledgeIndex(object : KnowledgeCacheStore {
        override fun load() = emptyList<CachedDocument>()
        override fun save(documents: List<CachedDocument>) = Unit
    })

    private fun live(topic: String, previous: String = ""): Retriever =
        ContextRetrieval(index.retriever(), topic, previous)

    @Test
    fun `both speakers reach a separate gate and cited answer only for useful meeting evidence`() = runBlocking {
        index.rebuild(listOf(KnowledgeDocument("contract.md",
            "# Atlas renewal\nDana owns the renewal. Legal approval is mandatory. Capacity is 250 seats.")), null)
        val turns = mutableListOf<Utterance>()
        lateinit var live: LiveSuggestionEngine
        val sources = object : Retriever, TranscriptAccess {
            private fun snapshot(): MeetingEvidence {
                val topic = live.context().conversationState.currentTopic
                return MeetingEvidence("s", turns, live(topic, turns.dropLast(1).lastOrNull()?.displayText.orEmpty()))
            }
            override suspend fun retrieve(query: String, limit: Int, minScore: Double) =
                snapshot().retrieve(query, limit, minScore)
            override fun byIds(ids: List<String>) = snapshot().byIds(ids)
        }
        val calls = mutableListOf<GenerationRequest>()
        val model = object : TextGenerator {
            override val providerId = "meeting-replay"
            override fun close() = Unit
            override suspend fun generate(request: GenerationRequest): GeneratedText {
                calls += request
                val prompt = request.prompt
                val answer = when {
                    prompt.startsWith("TRIGGER:") -> {
                        val score = if ("[contract.md#0]" in prompt) "0.9" else "0.1"
                        "RELEVANCE: $score\nHELPFULNESS: 0.9\nTIMING: 0.9\nNOVELTY: 0.9" +
                            if (prompt.startsWith("TRIGGER: PUSHBACK")) "\nDISAGREES: contract.md#0" else ""
                    }
                    prompt.startsWith("INTENT: RECALL") ->
                        "STATUS: answered\nANSWER: Dana owns the renewal.\nCITES: contract.md#0\nUTTERANCES: t0"
                    prompt.startsWith("INTENT: SURFACE") ->
                        "STATUS: answered\nANSWER: Check legal approval.\nCITES: contract.md#0"
                    else -> "STATUS: answered\nANSWER: Can we confirm 250 seats?\nCITES: contract.md#0" +
                        "\nDISAGREES: contract.md#0"
                }
                return GeneratedText(answer, providerId, 32, durationMs = 1)
            }
        }
        val engine = GroundedQueryEngine(sources, model, transcript = sources)
        live = LiveSuggestionEngine(engine, sources, window = { turns.map { it.id } })
        suspend fun say(text: String, mic: Boolean = false): SuggestionOutcome {
            val start = turns.size * 4_000L
            val turn = Utterance("t${turns.size}", "s", if (mic) Stream.ME else Stream.THEM,
                if (mic) SpeakerLabel.You else SpeakerLabel.Them, text, startMs = start, endMs = start + 2_000)
            turns += turn
            return live.onUtterance(turn, if (mic) OwnerMatch.Owner(0.99) else null)
        }
        assertEquals(SuggestionOutcome.NoTrigger, say("Dana is handling Atlas", mic = true))
        val cards = listOf(say("Who owns it?"), say("We decided to renew Atlas on Friday", mic = true),
            say("The Atlas contract covers 400 seats")).map { (it as SuggestionOutcome.Answered).suggestion }
        assertEquals(listOf(SuggestionKind.RECALL, SuggestionKind.SURFACE, SuggestionKind.PUSHBACK),
            cards.map { it.kind })
        assertTrue(cards.all { it.evidence.single().chunkId == "contract.md#0" })
        assertTrue(calls[2].prompt.contains("The reader spoke"))
        assertTrue(say("When does the cafeteria close?") is SuggestionOutcome.Suppressed)
        assertEquals(7, calls.size)
        assertEquals(4, calls.count { it.prompt.startsWith("TRIGGER:") })
        assertEquals(3L, live.metrics().shown)
    }

    @Test
    fun `a follow-up finds the right account and topic without changing the spoken question`() = runBlocking {
        index.rebuild(listOf(
            KnowledgeDocument("a.md", "# Atlas\n\nSomeone owns the supply depot."),
            KnowledgeDocument("b.md", "# Renewal\n\nNova renews in April."),
            KnowledgeDocument("accounts/atlas.md", "# Atlas renewal\n\nDana is responsible.")
        ), null)
        val query = "Who owns it?"
        val hits = live("Renewal", "We were discussing Atlas.").retrieve(query, 1, 0.35)
        assertEquals(listOf("accounts/atlas.md#0"), hits.map { it.chunkId })
        assertEquals("a.md", index.retriever().retrieve(query, 1, 0.35).single().sourceFile)
    }

    @Test
    fun `Mandarin Malay and Tamil questions can refer back to a named subject`() = runBlocking {
        index.rebuild(listOf(
            KnowledgeDocument("project.md", "# Atlas\n\nDana is responsible."),
            KnowledgeDocument("sales.md", "# 续约\n\n下周三签字。"),
            KnowledgeDocument("audit.txt", "பாதுகாப்பு தணிக்கை திங்கள் அன்று தொடங்கும்.")
        ), null)
        for ((subject, question, expected) in listOf(
            Triple("Atlas", "Siapa yang bertanggungjawab?", "project.md"),
            Triple("刚才讨论续约", "什么时候？", "sales.md"),
            Triple("பாதுகாப்பு தணிக்கை", "எப்போது?", "audit.txt")
        )) {
            val hits = live("", subject).retrieve(question, 2, 0.35)
            assertEquals(question, listOf(expected), hits.map { it.sourceFile })
        }
    }

    @Test
    fun `a stale topic cannot answer a new subject or turn filler into a citation`() = runBlocking {
        index.rebuild(listOf(KnowledgeDocument("old.md", "Renewal pricing targets")), null)
        val local = live("Pricing", "Renewal")
        for (query in listOf("What is the cafeteria schedule?", "Okay", "Thanks!", "")) {
            assertTrue(query, local.retrieve(query, 3, 0.35).isEmpty())
        }
    }

    @Test
    fun `rerank one bounded pool without inflating weak scores or duplicating citations`() = runBlocking {
        val general = Evidence("other.md", "Deadline", "Deadline deadline deadline", 1.0, "a")
        val specific = Evidence("guide.md", "Atlas", "Renewal deadline is Friday", 0.62, "b")
        val weak = specific.copy(score = 0.34, chunkId = "c")
        var searches = 0
        val base = KnowledgeRetriever { query, terms, limit, floor ->
            searches++
            assertEquals("What is the deadline?", query)
            assertTrue(terms.contains("atlas") && terms.contains("renewal"))
            assertTrue(limit in 3..12)
            assertEquals(0.35, floor, 0.0)
            listOf(general, weak, specific, specific)
        }
        val local = ContextRetrieval(base, "Renewal", "Meeting about Atlas")
        assertTrue(local.retrieve("What is the deadline?", 0, 0.35).isEmpty())
        assertEquals(listOf(specific, general), local.retrieve("What is the deadline?", 3, 0.35))
        assertEquals(1, searches)
    }

    @Test
    fun `a semantic paraphrase outranks incidental words and excludes a weak topic vector`() = runBlocking {
        val model = object : TextEmbedder {
            override val modelId = "semantic-fixture"
            override suspend fun embed(texts: List<String>) = texts.map { text ->
                when {
                    "old.md" in text -> floatArrayOf(0.2f, 1f)
                    "noise.md" in text -> floatArrayOf(0.3f, 1f)
                    else -> floatArrayOf(1f, 0f)
                }
            }
        }
        index.rebuild(listOf(
            KnowledgeDocument("old.md", "# Pricing\nWe postponed the renewal."),
            KnowledgeDocument("noise.md", "A delay at the airport."),
            KnowledgeDocument("guide.md", "# Reimbursement\nRefunds settle within five business days.")
        ), model)
        val hits = live("Pricing", "Renewal").retrieve("What is the chargeback delay?", 3, 0.35)
        assertEquals(listOf("guide.md", "noise.md"), hits.map { it.sourceFile })
        assertEquals(0.5, hits.first().score, 0.001)
    }

    @Test
    fun `moderate cosine with no matching topic or words is not sufficient`() = runBlocking {
        val model = object : TextEmbedder {
            override val modelId = "dense-background"
            override suspend fun embed(texts: List<String>) = texts.map {
                if ("train" in it) floatArrayOf(0.69f, 0.724f) else floatArrayOf(1f, 0f)
            }
        }
        index.rebuild(listOf(KnowledgeDocument("office.md", "Take a key for the office.")), model)
        assertTrue(live("").retrieve("When is the next train?", 3, 0.35).isEmpty())
    }

    @Test
    fun `topic expansion stays out of both web terms and embedding requests`() = runBlocking {
        val embeds = mutableListOf<String>()
        val provider = object : TextEmbedder {
            override val modelId = "stub"
            override suspend fun embed(texts: List<String>): List<FloatArray?> {
                embeds += texts
                return texts.map { floatArrayOf(1f) }
            }
        }
        index.rebuild(listOf(KnowledgeDocument("guide.md", "Android policy")), provider)
        embeds.clear()
        val web = mutableListOf<String>()
        val sources = WebEvidence(live("Pricing", "Atlas")) { web += it; emptyList() }
        sources.retrieve("Who owns it?", 2, 0.35)
        sources.retrieve("Web: Android release", 2, 0.35)
        assertEquals(listOf("Who owns it?", "Web: Android release"), embeds)
        assertEquals(listOf("Android release"), web)
    }
}
