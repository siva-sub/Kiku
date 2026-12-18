package com.kiku.pipeline.retrieval

import kotlin.math.ln

/**
 * Real Okapi BM25, not a token-overlap stand-in (ADR-0009).
 *
 * The lexical half of retrieval is what finds `SKU-4417`, a person's name and a number, all of which dense
 * vectors handle badly. Scoring follows the standard formula with [k1] term-frequency saturation and [b]
 * length normalisation, so a long document cannot win merely by containing a query term more times.
 */
class Bm25Index(
    private val k1: Double = 1.2,
    private val b: Double = 0.75
) {

    data class Hit(val chunkId: String, val rawScore: Double)

    private val chunks = mutableListOf<KnowledgeChunk>()
    private val termFrequencies = mutableListOf<Map<String, Int>>()
    private val lengths = mutableListOf<Int>()
    private val documentFrequency = mutableMapOf<String, Int>()
    private var averageLength = 0.0

    val size: Int get() = chunks.size

    fun rebuild(chunks: List<KnowledgeChunk>) {
        this.chunks.clear()
        this.chunks += chunks
        termFrequencies.clear()
        lengths.clear()
        documentFrequency.clear()

        var totalLength = 0
        for (chunk in chunks) {
            // A subject often appears only in a markdown heading. Do not index arbitrary path components.
            val tokens = SearchText.tokens("${chunk.headerBreadcrumb} ${chunk.text}")
            val frequencies = tokens.groupingBy { it }.eachCount()
            termFrequencies += frequencies
            lengths += tokens.size
            totalLength += tokens.size
            for (term in frequencies.keys) documentFrequency[term] = (documentFrequency[term] ?: 0) + 1
        }
        averageLength = if (chunks.isEmpty()) 0.0 else totalLength.toDouble() / chunks.size
    }

    /** All chunks containing at least one query term, ordered by raw BM25 score, then by chunk id for stability. */
    fun search(query: String, limit: Int = Int.MAX_VALUE): List<Hit> {
        if (chunks.isEmpty() || limit <= 0) return emptyList()
        val terms = SearchText.tokens(query).distinct().filterNot { it in QUESTION_WORDS }
        if (terms.isEmpty()) return emptyList()

        val scored = chunks.indices.mapNotNull { index ->
            val score = terms.sumOf { term -> scoreTerm(term, index) }
            if (score > 0.0) Hit(chunks[index].id, score) else null
        }
        return scored.sortedWith(compareByDescending<Hit> { it.rawScore }.thenBy { it.chunkId }).take(limit)
    }

    private fun scoreTerm(term: String, index: Int): Double {
        val frequency = termFrequencies[index][term] ?: return 0.0
        val df = documentFrequency[term] ?: return 0.0
        val idf = ln(1.0 + (chunks.size - df + 0.5) / (df + 0.5))
        val length = lengths[index].toDouble()
        val norm = 1.0 - b + b * if (averageLength == 0.0) 0.0 else length / averageLength
        val saturated = frequency * (k1 + 1) / (frequency + k1 * norm)
        return idf * saturated
    }

    private companion object {
        // RRF ranks the best lexical hit at 1 even if its only match is “the”. Avoid that false citation.
        val QUESTION_WORDS = setOf(
            "a", "an", "the", "in", "on", "to", "for", "of", "at", "with", "and", "or", "from", "by",
            "i", "we", "you", "it", "they", "our", "my", "your", "this", "that", "is", "are", "was", "were",
            "who", "what", "where", "why", "when", "how", "which", "do", "does", "did", "can", "could", "will",
            "be", "been", "being", "would", "should"
        )
    }
}
