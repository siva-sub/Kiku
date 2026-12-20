package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.retrieval.KnowledgeChunk
import com.kiku.pipeline.retrieval.TextEmbedder

/** Index and query permissions are distinct. Never infer which is intended from the batch size. */
internal class VoyageVectors(
    private val documents: Boolean,
    private val call: suspend (List<String>) -> List<FloatArray>
) : TextEmbedder {
    override val modelId: String = "voyage-4-lite:512:headings-v1"

    override fun documentInput(chunk: KnowledgeChunk) =
        listOf(chunk.headerBreadcrumb, chunk.text).filter(String::isNotBlank).joinToString("\n")

    override suspend fun embed(texts: List<String>): List<FloatArray?> {
        check(documents)
        return call(texts)
    }

    override suspend fun embedQuery(query: String): FloatArray? {
        check(!documents)
        return call(listOf(query)).singleOrNull()
    }
}

/** A host can reorder existing, filtered citations. It cannot add text or raise a citation’s gate score. */
internal class OptionalRerank(
    private val source: Retriever,
    private val order: suspend (String, List<String>) -> List<Int>?
) : Retriever {
    override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> {
        if (limit <= 0) return emptyList()
        val hits = source.retrieve(query, 12, minScore).asSequence()
            .filter { it.score in minScore..1.0 }.distinctBy { it.chunkId }.take(12).toList()
        if (hits.size < 2) return hits.take(limit)
        val ranked = order(query, hits.map { it.text.take(2_500) })
        return if (ranked?.sorted() == hits.indices.toList()) ranked.map(hits::get).take(limit)
        else hits.take(limit)
    }
}
