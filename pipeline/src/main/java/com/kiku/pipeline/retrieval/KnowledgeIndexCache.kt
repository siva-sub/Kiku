package com.kiku.pipeline.retrieval

import java.security.MessageDigest

/** A file whose chunks and vectors are unchanged since the last index, identified by its content hash. */
data class CachedDocument(
    val cacheKey: String,
    val relativePath: String,
    val contentHash: String,
    val chunks: List<KnowledgeChunk>,
    val embeddings: List<FloatArray?>,
    /** Deliverable id that produced [embeddings]; null when the file was indexed BM25-only. */
    val embeddingModelId: String? = null
)

/**
 * The incremental content-hash cache from ADR-0009: a file's chunks are re-embedded only when its bytes change,
 * and stale files are pruned on the next pass. It is deliberately a plain value so a caller can persist it;
 * this module does not own storage.
 */
class KnowledgeIndexCache {

    private val entries = LinkedHashMap<String, CachedDocument>()

    val size: Int get() = entries.size

    fun get(cacheKey: String): CachedDocument? = entries[cacheKey]

    fun put(document: CachedDocument) {
        entries[document.cacheKey] = document
    }

    fun retainOnly(keys: Set<String>) {
        entries.keys.retainAll(keys)
    }

    fun snapshot(): List<CachedDocument> = entries.values.toList()

    fun restore(documents: List<CachedDocument>) {
        entries.clear()
        documents.forEach { entries[it.cacheKey] = it }
    }

    fun clear() = entries.clear()

    companion object {
        /** Bump when chunking changes shape, so an old chunk layout is not silently reused. */
        const val CHUNKER_VERSION = 1

        fun key(relativePath: String, content: String): String =
            "$CHUNKER_VERSION:$relativePath:${hash(content)}"

        fun hash(text: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}

/** What the indexer is doing, surfaced verbatim so progress is a real count rather than a spinner. */
sealed interface KnowledgeIndexStatus {
    data object Idle : KnowledgeIndexStatus
    data object Scanning : KnowledgeIndexStatus
    data class Embedding(
        val completed: Int,
        val total: Int,
        /** One-based inclusive range of the batch currently in flight, or null between batches. */
        val activeRange: IntRange? = null
    ) : KnowledgeIndexStatus
    data class Completed(val chunkCount: Int, val denseChunkCount: Int) : KnowledgeIndexStatus
}

/** The outcome of one indexing pass. [degradedReason] is non-null when vectors were unavailable or failed. */
data class IndexReport(
    val fileCount: Int,
    val chunkCount: Int,
    val embeddedChunkCount: Int,
    val reusedFileCount: Int,
    val degradedReason: String? = null
)
