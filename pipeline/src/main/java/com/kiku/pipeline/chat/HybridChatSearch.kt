package com.kiku.pipeline.chat

import com.kiku.pipeline.retrieval.Bm25Index
import com.kiku.pipeline.retrieval.KnowledgeChunk
import com.kiku.pipeline.retrieval.SearchText
import com.kiku.pipeline.retrieval.TextEmbedder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicReference

/** Positions in the caller’s original list. Saved chat text is never a source of meeting citations. */
data class TextRanking(val indices: List<Int>, val usedSemantic: Boolean, val partialSemantic: Boolean)

/**
 * Local retrieval on the caller’s worker. The caller owns the on-device embedder and its lifetime. One
 * query and at most 24 new passages run sequentially in cancellable batches. Only digest-keyed vectors
 * survive a call; the current corpus, not the cache, determines which citations can be returned.
 */
class HybridChatSearch private constructor(
    private val current: AtomicReference<VectorCache>,
    private val pinned: VectorCache?
) {
    constructor() : this(AtomicReference(VectorCache()), null)

    /** Pin before reading files: clear() during assembly must invalidate even a not-yet-ranked corpus. */
    fun pin(): HybridChatSearch = HybridChatSearch(current, pinned ?: current.get())

    /** Retire cached vectors and prevent an in-flight search from embedding another batch or returning old hits. */
    fun clear() {
        current.set(VectorCache())
    }

    /** Fuse above-floor lexical and cosine ranks. Without a usable model, preserve BM25 scores and nearest. */
    suspend fun search(
        corpus: ChatCorpus, query: String, limit: Int, bm25Floor: Double, embedder: TextEmbedder?
    ): ChatRetrieval {
        currentCoroutineContext().ensureActive()
        val vectors = pinned ?: current.get()
        if (vectors !== current.get()) return NO_HITS
        if (limit <= 0 || query.isBlank() || corpus.passages.isEmpty()) return NO_HITS
        val lexical = ChatSearchIndex(corpus).search(query, limit, bm25Floor)
        currentCoroutineContext().ensureActive()
        val passages = corpus.passages
        val dense = if (embedder == null) NO_VECTORS else denseRanks(
            passages.map { it.citation.excerpt }, query, embedder, meetingOrder(passages), vectors
        )
        if (vectors !== current.get()) return NO_HITS
        if (!dense.usedSemantic) return lexical
        val positions = passages.indices.associateBy { passages[it].citation.citationId }
        val lexicalRanks = lexical.hits.mapNotNull { positions[it.citation.citationId] }
        val hits = fuse(lexicalRanks, dense.indices, limit).map { (index, score) ->
            ChatRetrievedPassage(passages[index].citation, score)
        }
        return ChatRetrieval(hits, hits.ifEmpty { lexical.nearest }, true, dense.partialSemantic)
    }

    /** Browse saved chats independently of evidence retrieval, retaining original indices even for ties. */
    suspend fun rankTexts(texts: List<String>, query: String, limit: Int, embedder: TextEmbedder?): TextRanking {
        currentCoroutineContext().ensureActive()
        val vectors = pinned ?: current.get()
        if (vectors !== current.get()) return NO_VECTORS
        if (limit <= 0 || query.isBlank() || texts.isEmpty()) return NO_VECTORS
        val bounded = texts.take(MAX_ENTRIES).map { it.take(MAX_HISTORY_CHARS) }
        val index = Bm25Index()
        index.rebuild(bounded.mapIndexed { i, text ->
            KnowledgeChunk(i.toString(), "", "", "", "", "", text)
        })
        val lexical = index.search(query, limit).filter { it.rawScore >= 0.01 }.map { it.chunkId.toInt() }
        currentCoroutineContext().ensureActive()
        val dense = if (embedder == null) NO_VECTORS else denseRanks(bounded, query, embedder, bounded.indices, vectors)
        if (vectors !== current.get()) return NO_VECTORS
        val ranks = fuse(lexical, dense.indices, limit).map { it.key }
        return TextRanking(ranks, dense.usedSemantic, dense.partialSemantic || bounded.size < texts.size)
    }

    // Give older meetings a chance before spending the entire cold batch on a long recent transcript.
    private fun meetingOrder(passages: List<ChatPassage>): List<Int> {
        val offsets = mutableMapOf<String, Int>()
        val depth = passages.map { passage ->
            val id = passage.citation.meetingId
            val offset = offsets[id] ?: 0
            offsets[id] = offset + 1
            offset
        }
        return passages.indices.sortedBy { depth[it] }
    }

    // ADR-0009 reciprocal rank fusion: raw BM25 and cosine scores do not share a scale. Lexical wins ties.
    private fun fuse(lexical: List<Int>, dense: List<Int>, limit: Int): List<Map.Entry<Int, Double>> {
        val scores = linkedMapOf<Int, Double>()
        for (ranks in listOf(lexical, dense)) {
            ranks.forEachIndexed { rank, index ->
                scores[index] = (scores[index] ?: 0.0) + 1.0 / (60 + rank + 1)
            }
        }
        return scores.entries.sortedByDescending { it.value }.take(limit)
    }

    private suspend fun denseRanks(
        texts: List<String>, query: String, embedder: TextEmbedder, order: Iterable<Int>, vectors: VectorCache
    ): TextRanking {
        if (vectors !== current.get()) return NO_VECTORS
        val model = embedder.modelId
        val gemma = model.contains("embeddinggemma", ignoreCase = true)
        val bounded = query.trim().take(MAX_QUERY_CHARS)
        val prompt = if (gemma) "task: search result | query: $bounded" else bounded
        val queryVector = encode(embedder, listOf(prompt))?.singleOrNull() ?: return NO_VECTORS
        val keys = texts.map { text ->
            currentCoroutineContext().ensureActive()
            VectorKey(model, ChatDigest.sha256(text.take(MAX_PASSAGE_CHARS)))
        }
        fillCache(texts, order, keys, vectors, gemma, embedder, queryVector.size)
        val floor = if (gemma) GEMMA_MIN_COSINE else MIN_COSINE
        return score(queryVector, keys, vectors, bounded, texts, floor)
    }

    private suspend fun fillCache(
        texts: List<String>, order: Iterable<Int>, keys: List<VectorKey>, vectors: VectorCache,
        gemma: Boolean, embedder: TextEmbedder, dimensions: Int
    ) {
        val pending = linkedMapOf<VectorKey, String>()
        for (index in order) {
            val key = keys[index]
            if (vectors[key] == null && texts[index].isNotBlank()) {
                val text = texts[index].take(MAX_PASSAGE_CHARS)
                pending[key] = if (gemma) "title: none | text: $text" else text
            }
            if (pending.size >= NEW_PASSAGES) break
        }
        for (batch in pending.entries.chunked(BATCH_SIZE)) {
            if (vectors !== current.get()) return
            val result = encode(embedder, batch.map { it.value }) ?: break
            result.forEachIndexed { i, vector ->
                if (vector != null && vector.size == dimensions) vectors[batch[i].key] = vector.copyOf()
            }
        }
    }

    private suspend fun score(
        query: FloatArray, keys: List<VectorKey>, vectors: VectorCache, question: String,
        texts: List<String>, floor: Double
    ): TextRanking {
        val identifiers = SearchText.tokens(question).filter { token -> token.any(Char::isDigit) }
        var compared = 0
        val matches = keys.mapIndexedNotNull { index, key ->
            currentCoroutineContext().ensureActive()
            val vector = vectors[key] ?: return@mapIndexedNotNull null
            if (vector.size != query.size) return@mapIndexedNotNull null
            compared++
            val cosine = SearchText.cosine(query, vector)
            if (cosine < floor) return@mapIndexedNotNull null
            // A semantic resemblance cannot substitute a different part number or price.
            if (identifiers.isNotEmpty() && !SearchText.tokens(texts[index]).containsAll(identifiers)) {
                return@mapIndexedNotNull null
            }
            index to cosine
        }
        currentCoroutineContext().ensureActive()
        val ranked = matches.sortedByDescending { it.second }.map { it.first }
        return TextRanking(ranked, compared > 0, compared in 1 until keys.size)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // Local model failure leaves BM25 intact.
    private suspend fun encode(embedder: TextEmbedder, texts: List<String>): List<FloatArray?>? {
        currentCoroutineContext().ensureActive()
        val vectors = try {
            embedder.embed(texts)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        return vectors?.takeIf { it.size == texts.size }?.map { vector ->
            vector?.takeIf { it.size in 1..MAX_DIMENSIONS && it.all(Float::isFinite) && it.any { v -> v != 0f } }
        }
    }

    private data class VectorKey(val model: String, val digest: String)

    private class VectorCache {
        private val entries = LinkedHashMap<VectorKey, FloatArray>(16, 0.75f, true)

        @Synchronized operator fun get(key: VectorKey): FloatArray? = entries[key]

        @Synchronized operator fun set(key: VectorKey, value: FloatArray) {
            entries[key] = value
            if (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        }
    }

    private companion object {
        val NO_HITS = ChatRetrieval(emptyList(), emptyList())
        val NO_VECTORS = TextRanking(emptyList(), false, false)
        const val MAX_ENTRIES = 2_048
        const val MAX_DIMENSIONS = 4_096
        const val MAX_HISTORY_CHARS = 2_000
        const val MAX_QUERY_CHARS = 1_000
        const val MAX_PASSAGE_CHARS = 600
        const val NEW_PASSAGES = 24
        const val BATCH_SIZE = 4
        // Conservative evidence gate, not a calibrated model confidence or quality claim.
        const val MIN_COSINE = 0.60
        // Bundled Q8_0 negative controls reached 0.616; prefer no evidence to a weak association.
        const val GEMMA_MIN_COSINE = 0.70
    }
}
