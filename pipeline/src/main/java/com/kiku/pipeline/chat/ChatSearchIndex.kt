package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.pipeline.retrieval.Bm25Index
import com.kiku.pipeline.retrieval.KnowledgeChunk

data class ChatRetrievedPassage(val citation: ChatCitation, val score: Double)

/**
 * The lexical floor for chat retrieval (ADR-0009/0029).
 *
 * BM25 is the supported configuration: a meeting name, a product code or a number stays retrievable without an
 * embedding deliverable. Hits below the floor are returned only as [nearest], which is what lets an insufficient
 * answer offer passages without presenting them as proof. [HybridChatSearch] can augment this index with
 * local vectors; [partialSemantic] means only a subset of the indexed passages was compared by cosine.
 */
data class ChatRetrieval(
    val hits: List<ChatRetrievedPassage>,
    val nearest: List<ChatRetrievedPassage>,
    val usedSemantic: Boolean = false,
    val partialSemantic: Boolean = false
)

class ChatSearchIndex(private val corpus: ChatCorpus) {

    private val byId = corpus.passages.associateBy { it.citation.citationId }
    private val bm25 = Bm25Index().apply {
        rebuild(corpus.passages.map { passage ->
            KnowledgeChunk(
                id = passage.citation.citationId,
                sourceFile = passage.citation.meetingId,
                relativePath = passage.citation.meetingTitle,
                folderBreadcrumb = "",
                documentTitle = passage.citation.meetingTitle,
                headerBreadcrumb = when (passage.citation) {
                    is ChatCitation.Transcript -> "Transcript"
                    is ChatCitation.ReaderNote -> "Reader notes"
                },
                text = passage.searchText
            )
        })
    }

    fun search(query: String, limit: Int, bm25Floor: Double): ChatRetrieval {
        if (limit <= 0 || query.isBlank()) return ChatRetrieval(emptyList(), emptyList())
        val scored = bm25.search(query, limit * 6).mapNotNull { hit ->
            byId[hit.chunkId]?.let { ChatRetrievedPassage(it.citation, hit.rawScore) }
        }
        val hits = scored.filter { it.score >= bm25Floor }.take(limit)
        val nearest = if (hits.isEmpty()) scored.take(limit) else hits
        return ChatRetrieval(hits = hits, nearest = nearest)
    }
}
