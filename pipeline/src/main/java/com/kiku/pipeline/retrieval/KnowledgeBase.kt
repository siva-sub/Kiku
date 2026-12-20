package com.kiku.pipeline.retrieval

import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.session.MeetingFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The local knowledge base (ADR-0009): heading chunks, incremental content-hash cache, real BM25, and optional
 * dense cosine fused by reciprocal rank fusion with `k = 60`.
 *
 * BM25 is the floor, not a fallback: a device with no embedding deliverable indexes and searches every document
 * lexically. When vectors are present, the two ranked lists are fused by rank (not by raw score), because BM25
 * scores and cosine similarities are not comparable scales — the reason RRF exists.
 */
class KnowledgeBase(
    private val embedder: TextEmbedder? = null,
    /** Raw BM25 score below which a lexical hit is not worth putting into the fused list. */
    private val bm25Floor: Double = 0.01,
    private val denseFloor: Double = 0.10,
    private val rrfK: Int = 60,
    private val embeddingBatchSize: Int = 16,
    private val cachedOnly: Boolean = false
) {

    private val cache = KnowledgeIndexCache()
    private val bm25 = Bm25Index()
    private val vectors = mutableMapOf<String, FloatArray>()
    private var chunks: List<KnowledgeChunk> = emptyList()

    var status: KnowledgeIndexStatus = KnowledgeIndexStatus.Idle
        private set

    /** Set when an embedding call failed; retrieval is still valid and has degraded to BM25. */
    var degradedReason: String? = null
        private set

    val chunkCount: Int get() = chunks.size
    val denseChunkCount: Int get() = vectors.size
    val isIndexed: Boolean get() = chunks.isNotEmpty()

    suspend fun index(
        documents: List<KnowledgeDocument>,
        onProgress: (KnowledgeIndexStatus) -> Unit = {}
    ): IndexReport {
        status = KnowledgeIndexStatus.Scanning
        onProgress(status)
        degradedReason = null
        vectors.clear()

        val currentKeys = mutableSetOf<String>()
        val collected = collect(documents, currentKeys)
        chunks = collected.chunks
        if (embedder != null && collected.pending.isNotEmpty()) {
            embedPending(collected.pending, onProgress)
        }
        writeCache(currentKeys, collected.entries)

        bm25.rebuild(chunks)
        status = KnowledgeIndexStatus.Completed(chunks.size, vectors.size)
        onProgress(status)
        return IndexReport(
            fileCount = documents.size,
            chunkCount = chunks.size,
            embeddedChunkCount = vectors.size,
            reusedFileCount = collected.reusedFiles,
            degradedReason = degradedReason
        )
    }

    private data class Collected(
        val chunks: List<KnowledgeChunk>,
        val pending: List<KnowledgeChunk>,
        val entries: List<CachedDocument>,
        val reusedFiles: Int
    )

    private suspend fun collect(documents: List<KnowledgeDocument>, currentKeys: MutableSet<String>): Collected {
        val assembled = mutableListOf<KnowledgeChunk>()
        val pending = mutableListOf<KnowledgeChunk>()
        val entries = mutableListOf<CachedDocument>()
        var reusedFiles = 0

        for (file in documents.sortedBy { it.relativePath }) {
            currentCoroutineContext().ensureActive()
            val document = file.searchable()
            val contentHash = KnowledgeIndexCache.hash(document.content)
            val cacheKey = KnowledgeIndexCache.key(document.relativePath, document.content)
            currentKeys += cacheKey
            val cached = cache.get(cacheKey)
            val fileChunks = cached?.chunks ?: MarkdownChunker.chunk(document)
            assembled += fileChunks
            if (cached != null) reusedFiles++

            val reuseVectors = cached != null &&
                cached.embeddings.size == fileChunks.size &&
                cached.embeddings.all { it != null } &&
                cached.embeddingModelId == embedder?.modelId
            val vectorsForFile = if (reuseVectors) cached?.embeddings ?: emptyList() else emptyList()
            if (reuseVectors) {
                fileChunks.forEachIndexed { index, chunk ->
                    vectorsForFile.getOrNull(index)?.let { vectors[chunk.id] = it }
                }
            } else if (embedder != null && !cachedOnly) {
                pending += fileChunks
            }
            entries += CachedDocument(
                cacheKey = cacheKey,
                relativePath = document.relativePath,
                contentHash = contentHash,
                chunks = fileChunks,
                embeddings = vectorsForFile,
                embeddingModelId = if (reuseVectors) embedder?.modelId else null
            )
        }
        return Collected(assembled, pending, entries, reusedFiles)
    }

    /** A linked folder can also contain Kiku exports. Never index version history or personal note layers. */
    private fun KnowledgeDocument.searchable(): KnowledgeDocument {
        if (MeetingFile.SCHEMA !in content) return this
        val meeting = MeetingFile.parse(content)
        if (meeting.frontmatter["schema"] != MeetingFile.SCHEMA) return this
        // Use only exported transcript turns, even for mixed-format notes with headings inside My notes.
        return copy(content = meeting.transcript.joinToString("\n") { "${it.speaker}: ${it.text}" })
    }

    private fun writeCache(currentKeys: Set<String>, entries: List<CachedDocument>) {
        cache.retainOnly(currentKeys)
        entries.forEach { entry ->
            val embeddings = if (entry.embeddingModelId == embedder?.modelId && entry.embeddings.isNotEmpty()) {
                entry.embeddings
            } else {
                entry.chunks.map { vectors[it.id] }
            }
            val modelId = if (embeddings.any { it != null }) embedder?.modelId else null
            cache.put(entry.copy(embeddings = embeddings, embeddingModelId = modelId))
        }
    }

    private suspend fun embedPending(
        pending: List<KnowledgeChunk>,
        onProgress: (KnowledgeIndexStatus) -> Unit
    ) {
        var completed = 0
        status = KnowledgeIndexStatus.Embedding(0, pending.size)
        onProgress(status)
        for (batch in pending.chunked(embeddingBatchSize.coerceAtLeast(1))) {
            status = KnowledgeIndexStatus.Embedding(
                completed,
                pending.size,
                (completed + 1)..minOf(completed + batch.size, pending.size)
            )
            onProgress(status)
            val result = runCatching { embedder?.embed(batch.map(embedder::documentInput)) }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                degradedReason = "embedding failed: ${it.message ?: it::class.simpleName}"
                null
            }
            if (result == null || result.size != batch.size) {
                if (degradedReason == null) degradedReason = "embedding returned the wrong number of vectors"
            } else {
                batch.forEachIndexed { index, chunk -> result[index]?.let { vectors[chunk.id] = it } }
            }
            completed += batch.size
            status = KnowledgeIndexStatus.Embedding(completed, pending.size)
            onProgress(status)
        }
    }

    suspend fun search(query: String, limit: Int = 5, minScore: Double = 0.0): List<SearchHit> {
        if (chunks.isEmpty() || limit <= 0) return emptyList()
        val lexical = bm25.search(query, limit * 6).filter { it.rawScore >= bm25Floor }
        val dense = denseHits(query, limit * 6)
        val fused = reciprocalRankFusion(
            listOf(lexical.map { it.chunkId }, dense.map { it.first })
        )
        val bm25Scores = lexical.associate { it.chunkId to it.rawScore }
        val denseScores = dense.toMap()
        val byId = chunks.associateBy { it.id }
        return fused.mapNotNull { (chunkId, ranked) ->
            val chunk = byId[chunkId] ?: return@mapNotNull null
            SearchHit(
                chunk = chunk,
                bm25Score = bm25Scores[chunkId] ?: 0.0,
                denseScore = denseScores[chunkId] ?: 0.0,
                rrfScore = ranked.raw,
                score = ranked.normalised
            )
        }.filter { it.score >= minScore }.take(limit)
    }

    private suspend fun denseHits(query: String, limit: Int): List<Pair<String, Double>> {
        val model = embedder ?: return emptyList()
        if (vectors.isEmpty()) return emptyList()
        val queryVector = runCatching { model.embedQuery(query) }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            degradedReason = "query embedding failed: ${it.message ?: it::class.simpleName}"
            null
        } ?: return emptyList()
        return vectors.entries
            .map { (chunkId, vector) -> chunkId to SearchText.cosine(queryVector, vector) }
            .filter { it.second >= denseFloor }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit)
    }

    private data class Fused(val raw: Double, val normalised: Double)

    private fun reciprocalRankFusion(rankedLists: List<List<String>>): List<Pair<String, Fused>> {
        val active = rankedLists.filter { it.isNotEmpty() }
        if (active.isEmpty()) return emptyList()
        val raw = mutableMapOf<String, Double>()
        active.forEach { list ->
            list.forEachIndexed { index, id -> raw[id] = (raw[id] ?: 0.0) + 1.0 / (rrfK + index + 1) }
        }
        val maximum = active.size.toDouble() / (rrfK + 1)
        return raw.entries
            .map { it.key to Fused(it.value, it.value / maximum) }
            .sortedWith(compareByDescending<Pair<String, Fused>> { it.second.raw }.thenBy { it.first })
    }

    /** Narrow adapter for [com.kiku.pipeline.query.QueryEngine]; keeps the engine testable against a fake index. */
    fun retriever(defaultLimit: Int = 5, defaultMinScore: Double = 0.0): Retriever = object : Retriever {
        override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<com.kiku.core.Evidence> =
            search(
                query = query,
                limit = if (limit > 0) minOf(limit, defaultLimit) else defaultLimit,
                minScore = maxOf(minScore, defaultMinScore)
            ).map { it.chunk.toEvidence(it.score, query) }
    }

    fun cacheSnapshot(): List<CachedDocument> = cache.snapshot()

    fun restoreCache(documents: List<CachedDocument>) = cache.restore(documents)

    fun clear() {
        chunks = emptyList()
        vectors.clear()
        bm25.rebuild(emptyList())
        cache.clear()
        degradedReason = null
        status = KnowledgeIndexStatus.Idle
    }
}
