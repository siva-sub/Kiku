package com.kiku.pipeline.retrieval

/**
 * The optional dense half of ADR-0009's hybrid retrieval.
 *
 * A null element means that text could not be embedded; the indexer keeps the chunk and BM25 can still find
 * it. The whole embedder is optional: without one, retrieval is BM25-only, which ADR-0009 makes a supported
 * configuration rather than a degraded failure.
 */
interface TextEmbedder : AutoCloseable {

    /** Deliverable id and quantization, used to invalidate cached vectors when the model changes. */
    val modelId: String

    /** Hosted encoders can exclude file paths and distinguish documents from questions, even batches of one. */
    fun documentInput(chunk: KnowledgeChunk): String = chunk.embeddingText

    suspend fun embedQuery(query: String): FloatArray? = embed(listOf(query)).firstOrNull()

    /** One vector per input, in input order. Implementations must return [texts].size elements. */
    suspend fun embed(texts: List<String>): List<FloatArray?>

    override fun close() = Unit
}
