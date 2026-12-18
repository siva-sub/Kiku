package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionTrash
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HybridChatSearchTest {

    @get:Rule
    val tmp = TemporaryFolder()
    private val fixture by lazy { ChatFixture(tmp.newFolder()) }
    private val conversations by lazy { ChatStore(tmp.newFolder()) }
    private val search = HybridChatSearch()
    private val embedder = ToyVectors()
    private val question = "When does delivery happen?"

    private class ToyVectors(override val modelId: String = "toy") : TextEmbedder {
        val seen = mutableListOf<String>()

        override suspend fun embed(texts: List<String>): List<FloatArray> = texts.map { text ->
            seen += text
            when {
                "delivery" in text || "4417" == text -> floatArrayOf(2f, 0f, 0f)
                "ships" in text -> floatArrayOf(1f, 0f, 0f)
                "astronomy" in text -> floatArrayOf(0f, 0f, 1f)
                else -> floatArrayOf(0f, 1f, 0f)
            }
        }
    }

    @Test
    fun `weak Gemma similarity and auxiliary verbs alone do not establish evidence`() = runTest {
        val gemma = object : TextEmbedder {
            override val modelId = "embeddinggemma-2-text-q8-0-gguf"
            override suspend fun embed(texts: List<String>) = texts.map {
                if (it.startsWith("task: ")) floatArrayOf(1f, 0f) else floatArrayOf(.64f, .77f)
            }
        }
        val passage = listOf("The invoice must be paid before Friday.")
        assertTrue(search.rankTexts(passage, "Discoveries about Saturn?", 1, gemma).indices.isEmpty())
        assertTrue(search.rankTexts(passage, "When will the product be available?", 1, null).indices.isEmpty())
        assertEquals(listOf(0), search.rankTexts(passage, "What about the invoice?", 1, gemma).indices)
    }

    private fun seed() {
        fixture.meeting("m1", "Roadmap", 1000, listOf(
            fixture.line("m1", "Cargo ships Friday.", 100, id = "cargo"),
            fixture.line("m1", "SKU-4417 costs fifty dollars.", 200)
        ))
        fixture.meeting("m2", "Purchasing", 2000, listOf(
            fixture.line("m2", "Hardware ships tomorrow.", 100)
        ))
    }

    private fun corpus(scope: ChatScope = ChatScope.AllActive): ChatCorpus =
        ChatCorpusBuilder(fixture.sessions, fixture.notes).build(ChatScopeResolver(fixture.sessions).resolve(scope))

    private fun engine() = GroundedChatEngine(
        conversations, fixture.sessions, fixture.notes, ScriptedTextGenerator("fake") { error("no generation") }
    )

    @Test
    fun `saved chat browsing ranks original indices and uses task prefixes only for EmbeddingGemma`() = runTest {
        val texts = listOf("Roadmap for SKU-4417", "Cargo ships Friday.", "Unrelated")
        val lexical = search.rankTexts(texts, "4417", 1, null)
        assertEquals(TextRanking(listOf(0), false, false), lexical)
        val model = ToyVectors("vendor/EmbeddingGemma-2")
        assertEquals(TextRanking(listOf(1), true, false), search.rankTexts(texts, question, 2, model))
        assertTrue("task: search result | query: $question" in model.seen)
        assertTrue("title: none | text: Cargo ships Friday." in model.seen)
        search.rankTexts(texts, question, 2, embedder)
        assertTrue(question in embedder.seen)
        assertTrue("Cargo ships Friday." in embedder.seen)
    }

    @Test
    fun `paraphrases find scoped citations but unrelated questions yield no evidence`() = runTest {
        seed()
        val all = search.search(corpus(), question, 5, 0.01, embedder)
        assertTrue(all.usedSemantic)
        assertFalse(all.partialSemantic)
        assertEquals(setOf("m1", "m2"), all.hits.map { it.citation.meetingId }.toSet())
        val one = search.search(corpus(ChatScope.Selected(listOf("m1"))), question, 5, 0.01, embedder)
        assertEquals("Cargo ships Friday.", one.hits.single().citation.excerpt)
        assertTrue(search.search(corpus(), "astronomy", 5, 0.01, embedder).hits.isEmpty())
    }

    @Test
    fun `numbers outrank misleading vectors and missing embeddings preserve BM25 floors`() = runTest {
        seed()
        val corpus = corpus()
        val number = search.search(corpus, "4417", 1, 0.01, embedder)
        assertTrue("4417" in number.hits.single().citation.excerpt)
        val lexical = ChatSearchIndex(corpus).search("SKU-4417", 5, 100.0)
        assertEquals(lexical, search.search(corpus, "SKU-4417", 5, 100.0, null))
        val broken = object : TextEmbedder {
            override val modelId = "broken"
            override suspend fun embed(texts: List<String>): List<FloatArray?> = error("unavailable")
        }
        assertEquals(lexical, search.search(corpus, "SKU-4417", 5, 100.0, broken))
    }

    @Test
    fun `an archive expires prepared evidence and cached passages for selected and all active scopes`() = runTest {
        seed()
        val engine = engine()
        val selected = ChatScope.Selected(listOf("m1"))
        val id = engine.createConversation(selected).id
        val prepared = engine.prepareWithSearch(id, question, search, embedder) as ChatTurnResult.Started
        assertTrue(fixture.sessions.archive("m1"))

        val result = engine.answer(prepared.turn) as ChatTurnResult.Finished
        assertEquals(ChatFailureReason.CITED_SOURCE_UNAVAILABLE, result.turn.assistantMessage.failure?.reason)
        assertTrue(result.turn.assistantMessage.citations.isEmpty())
        assertTrue(search.search(corpus(selected), question, 5, 0.01, embedder).nearest.isEmpty())
        val active = search.search(corpus(), question, 5, 0.01, embedder)
        assertEquals(listOf("m2"), active.hits.map { it.citation.meetingId })
        assertTrue(fixture.sessions.unarchive("m1"))
        assertEquals(1, search.search(corpus(selected), question, 5, 0.01, embedder).hits.size)
    }

    @Test
    fun `cached passages cannot restore hidden turns or trashed meetings`() = runTest {
        seed()
        search.search(corpus(), question, 5, 0.01, embedder)
        assertTrue(MeetingEditor(fixture.sessions).hideUtterance("m1", "cargo"))
        assertTrue(SessionTrash(fixture.sessions).move("m2"))
        val result = search.search(corpus(), question, 5, 0.01, embedder)
        assertTrue(result.hits.isEmpty())
        assertTrue(result.nearest.isEmpty())
        val fresh = ToyVectors("another")
        search.search(corpus(), question, 5, 0.01, fresh)
        assertTrue(fresh.seen.none { "ships" in it })
    }

    @Test
    fun `an invalidation during corpus construction discards copied evidence before any embedding`() = runTest {
        seed()
        val scan = search.pin()
        val copied = corpus()
        assertTrue(fixture.sessions.archive("m1"))
        search.clear()

        val meetings = scan.search(copied, "ships", 5, 0.01, embedder)
        val chats = scan.rankTexts(listOf("Cargo ships Friday."), "ships", 5, embedder)

        assertTrue(meetings.hits.isEmpty() && meetings.nearest.isEmpty())
        assertTrue(chats.indices.isEmpty())
        assertTrue(embedder.seen.isEmpty())
        val fresh = search.pin().search(corpus(), question, 5, 0.01, embedder)
        assertEquals(listOf("m2"), fresh.hits.map { it.citation.meetingId })
        assertTrue(embedder.seen.none { "Friday" in it })
    }

    @Test
    fun `invalidating during query embedding stops subsequent batches and lexical matches`() = runTest {
        seed()
        val invalidating = object : TextEmbedder {
            override val modelId = "invalidating"
            override suspend fun embed(texts: List<String>): List<FloatArray> {
                search.clear()
                return embedder.embed(texts)
            }
        }

        val meetings = search.search(corpus(), "ships", 5, 0.01, invalidating)
        val chats = search.rankTexts(listOf("Cargo ships Friday."), "ships", 5, invalidating)

        assertEquals(listOf("ships", "ships"), embedder.seen)
        assertTrue(meetings.hits.isEmpty() && meetings.nearest.isEmpty())
        assertTrue(chats.indices.isEmpty())
    }

    @Test
    fun `cold work is capped and subsequent queries cover missing passages until clear or model change`() = runTest {
        fixture.meeting("m1", "Plan", 1000, (1..40).map { fixture.line("m1", "Item $it ships", it.toLong()) })
        val corpus = corpus()
        val cold = search.search(corpus, question, 5, 0.01, embedder)
        assertTrue(cold.partialSemantic)
        assertTrue(embedder.seen.size in 2..33)
        val warm = search.search(corpus, question, 5, 0.01, embedder)
        assertFalse(warm.partialSemantic)
        assertEquals(40, embedder.seen.count { "ships" in it })
        assertTrue(search.search(corpus, question, 5, 0.01, ToyVectors("new")).partialSemantic)
        search.clear()
        assertTrue(search.search(corpus, question, 5, 0.01, embedder).partialSemantic)
    }

    @Test
    fun `preparation and retry freeze only selected semantic excerpts without duplicating the question`() = runTest {
        seed()
        val engine = engine()
        val id = engine.createConversation(ChatScope.Selected(listOf("m1"))).id
        val first = engine.prepareWithSearch(id, question, search, embedder) as ChatTurnResult.Started
        assertEquals("Cargo ships Friday.", first.turn.request.excerpts.single().excerpt)
        assertEquals(ChatRetrievalMode.HYBRID, first.turn.request.search.retrievalMode)
        engine.cancel(first.turn)
        val retry = engine.prepareRetryWithSearch(id, first.turn.assistantMessage.id, search, embedder)
        val second = (retry as ChatTurnResult.Started).turn
        assertEquals(first.turn.request.excerpts, second.request.excerpts)
        assertTrue(second.request.history.isEmpty())
        assertEquals(first.turn.userMessage.id, second.userMessage.id)
        assertEquals(3, conversations.load(id)?.messages?.size)
        assertTrue(embedder.seen.none { "Hardware" in it })
    }

    @Test
    fun `scope changes while embedding reject the stale turn before persistence`() = runTest {
        seed()
        val engine = engine()
        val id = engine.createConversation(ChatScope.AllActive).id
        val changing = object : TextEmbedder {
            override val modelId = "changing"
            override suspend fun embed(texts: List<String>): List<FloatArray> {
                engine.setScope(id, ChatScope.Selected(listOf("m1")))
                return embedder.embed(texts)
            }
        }
        val result = engine.prepareWithSearch(id, question, search, changing) as ChatTurnResult.Rejected
        assertEquals(ChatFailureReason.SCOPE_CHANGED, result.failure.reason)
        assertTrue(conversations.load(id)?.messages.orEmpty().isEmpty())
    }

    @Test
    fun `partial semantic coverage is visible to both the model and persisted provenance`() = runTest {
        fixture.meeting("m1", "Plan", 1000, (1..40).map { fixture.line("m1", "Item $it ships", it.toLong()) })
        val engine = engine()
        val id = engine.createConversation(ChatScope.AllActive).id
        val turn = (engine.prepareWithSearch(id, question, search, embedder) as ChatTurnResult.Started).turn
        assertTrue(turn.request.search.partialSemantic)
        assertTrue("SEARCH: incomplete" in turn.request.prompt)
        val cancelled = engine.cancel(turn) as ChatTurnResult.Finished
        assertEquals(false, cancelled.turn.assistantMessage.engine?.searchComplete)
        assertEquals("hybrid", cancelled.turn.assistantMessage.engine?.retrievalMode)
    }

    @Test
    fun `cancelling retrieval never leaves a pending turn or falls back to lexical evidence`() = runTest {
        seed()
        val engine = engine()
        val id = engine.createConversation(ChatScope.AllActive).id
        val entered = CompletableDeferred<Unit>()
        val blocked = object : TextEmbedder {
            override val modelId = "blocked"
            override suspend fun embed(texts: List<String>): List<FloatArray?> {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        val job = launch { engine.prepareWithSearch(id, "ships", search, blocked) }
        entered.await()
        job.cancelAndJoin()
        assertTrue(conversations.load(id)?.messages.orEmpty().isEmpty())
        val result = engine.prepareWithSearch(id, "astronomy", search, embedder) as ChatTurnResult.Finished
        assertEquals(ChatMessageStatus.INSUFFICIENT, result.turn.assistantMessage.status)
    }
}
