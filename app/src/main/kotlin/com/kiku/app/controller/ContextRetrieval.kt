package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.retrieval.SearchHit

/** Raw scores are transient ranking features. Only the fused score travels with a citation. */
internal data class Candidate(val evidence: Evidence, val lexical: Double = 0.0, val cosine: Double = 0.0)

/** Keep the original request separate from the terms for on-device retrieval only. */
internal fun interface KnowledgeRetriever : Retriever {
    suspend fun search(query: String, localTerms: String, limit: Int, minScore: Double): List<Evidence>

    suspend fun candidates(query: String, localTerms: String, limit: Int, minScore: Double): List<Candidate> =
        search(query, localTerms, limit, minScore).map { Candidate(it) }

    override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> =
        search(query, query, limit, minScore)

    companion object {
        fun scored(fetch: suspend (String, String, Int, Double) -> List<SearchHit>): KnowledgeRetriever =
            object : KnowledgeRetriever {
                override suspend fun search(query: String, localTerms: String, limit: Int, minScore: Double) =
                    candidates(query, localTerms, limit, minScore).map { it.evidence }

                override suspend fun candidates(query: String, localTerms: String, limit: Int, minScore: Double) =
                    fetch(query, localTerms, limit, minScore).map {
                        Candidate(it.chunk.toEvidence(it.score, localTerms), it.bm25Score, it.denseScore)
                    }
            }
    }
}

/**
 * One bounded search per proactive trigger. The caller wraps this in WebEvidence, never the other
 * way around. Only the original, cited excerpts enter the gate and answer as untrusted EVIDENCE data.
 */
internal class ContextRetrieval(
    private val base: KnowledgeRetriever, topic: String, previous: String = ""
) : Retriever {
    private val hints = (terms(topic.take(96)).take(4) + terms(previous.takeLast(240)).takeLast(8)).toSet()

    override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> {
        if (limit <= 0) return emptyList()
        val utterance = query.takeLast(512)
        val focus = terms(utterance).takeLast(16).toSet()
        val context = hints - focus
        if (focus.isEmpty() && (context.isEmpty() || !followUp.containsMatchIn(utterance))) return emptyList()

        // A fresh subject must not pull the previous account into its embedding. Short elliptical
        // questions, on the other hand, need a subject before either retrieval channel can help.
        val referential = focus.isEmpty() || reference.containsMatchIn(utterance)
        val localTerms = (if (referential) focus + context else focus).joinToString(" ")
        val pool = base.candidates(query, localTerms, MAX_CANDIDATES, minScore).take(MAX_CANDIDATES)
            .filter { it.evidence.score in minScore..1.0 }
        val peak = pool.maxOfOrNull { it.lexical }?.takeIf { it > 0.0 } ?: 1.0
        return pool.mapNotNull { candidate ->
            val hit = candidate.evidence
            val words = terms("${hit.headerBreadcrumb.take(200)} ${hit.text.take(2_000)}").toSet()
            val direct = focus.count { it in words }
            val shared = context.count { it in words }
            val dense = candidate.cosine.coerceIn(0.0, 1.0)
            val semantic = dense >= SEMANTIC_FLOOR && (shared == 0 || referential)
            val topicMatch = referential && shared > 0
            if (direct == 0 && !topicMatch && !semantic) return@mapNotNull null
            // Normalize BM25 within this bounded pool. Never substitute the rerank score for RRF.
            val relevance = 2.0 * dense + 0.5 * candidate.lexical / peak + direct.coerceAtMost(4) * 0.8 +
                shared.coerceAtMost(3) * 0.4
            hit to relevance
        }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.chunkId }.take(limit)
    }

    private companion object {
        const val MAX_CANDIDATES = 12
        // Quantized multilingual vectors can give unrelated text moderate positive cosine.
        // This guard is for dense-only candidates, never ones supported by the words of the turn.
        const val SEMANTIC_FLOOR = 0.72
        val reference = Regex(
            """\b(it|this|that|those|its|their|them|the deadline|the owner|the timeline)\b""", RegexOption.IGNORE_CASE
        )
        val word = Regex("""[\p{L}\p{M}\p{N}]+""")
        val followUp = Regex(
            """\b(who|what|which|where|when|how|why|siapa|bila|bagaimana|berapa)\b""" +
                "|谁|什么时候|怎么办|多少|யார்|எப்போது|எப்படி|எவ்வளவு", RegexOption.IGNORE_CASE
        )
        val stop = setOf(
            "a", "an", "the", "in", "on", "to", "for", "of", "at", "with", "and", "or", "from", "by",
            "i", "we", "you", "it", "they", "our", "my", "your", "this", "that", "is", "are", "was", "were",
            "who", "what", "where", "why", "when", "how", "which", "do", "does", "did", "can", "could",
            "will", "be", "been", "being", "would", "should", "about", "its", "owns", "responsible",
            "siapa", "yang", "bertanggungjawab", "bila", "bagaimana", "berapa", "itu", "ini",
            "谁负责", "什么时候", "怎么办", "多少", "யார்", "எப்போது", "எப்படி", "எவ்வளவு",
            "yes", "no", "okay", "ok", "thanks", "thank", "um", "uh"
        )

        // A Mandarin subject in a heading can be embedded in a longer, unspaced utterance.
        fun terms(text: String): List<String> = word.findAll(text.lowercase()).map { it.value }
            .filter { it.length in 2..48 && it !in stop }
            .flatMap { token ->
                if (token.length > 2 && token.all { it in '\u4e00'..'\u9fff' }) {
                    token.windowed(2) + token
                } else listOf(token)
            }.distinct().toList()
    }
}
