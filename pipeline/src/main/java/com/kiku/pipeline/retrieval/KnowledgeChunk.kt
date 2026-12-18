package com.kiku.pipeline.retrieval

import com.kiku.core.Evidence

/**
 * One indexed unit of the reader's knowledge base (ADR-0009).
 *
 * [text] is what the reader sees and what BM25 scores. [headerBreadcrumb] is carried separately so the UI can
 * show where the passage came from without repeating the heading inside the passage. [relativePath] and
 * [folderBreadcrumb] keep the document identity stable across a move of the knowledge folder.
 */
data class KnowledgeChunk(
    val id: String,
    val sourceFile: String,
    val relativePath: String,
    val folderBreadcrumb: String,
    val documentTitle: String,
    val headerBreadcrumb: String,
    val text: String
) {
    /** `sales/pricing.md > Pricing > Unit Economics` — the line the suggestion card must display. */
    val displayBreadcrumb: String
        get() = listOf(relativePath.ifBlank { sourceFile }, headerBreadcrumb)
            .filter { it.isNotBlank() }
            .joinToString(" > ")

    /**
     * ADR-0009 prepends the breadcrumb to the text that is embedded, because "40 seats" in a pricing document
     * and "40 seats" in an incident note mean different things. Display still uses [text].
     */
    val embeddingText: String
        get() = listOf(displayBreadcrumb, text).filter { it.isNotBlank() }.joinToString("\n")

    fun toEvidence(score: Double, query: String = ""): Evidence = Evidence(
        sourceFile = relativePath.ifBlank { sourceFile },
        headerBreadcrumb = headerBreadcrumb.take(MAX_HEADER_CHARS),
        text = excerpt(query),
        score = score,
        chunkId = id
    )

    /** A word-count budget alone can select an entire file in languages without spaces. */
    private fun excerpt(query: String): String {
        if (text.length <= MAX_EXCERPT_CHARS) return text
        val match = SearchText.tokens(query).distinct().sortedByDescending { it.length }.take(16)
            .firstNotNullOfOrNull { term -> text.indexOf(term, ignoreCase = true).takeIf { it >= 0 } } ?: 0
        val start = (match - MAX_EXCERPT_CHARS / 3).coerceIn(0, text.length - MAX_EXCERPT_CHARS)
        return text.substring(start, start + MAX_EXCERPT_CHARS)
            .trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }
    }

    private companion object {
        const val MAX_EXCERPT_CHARS = 2_000
        const val MAX_HEADER_CHARS = 200
    }
}

/** A file as the indexer sees it. [relativePath] is the stable identity; content is hashed, never trusted. */
data class KnowledgeDocument(val relativePath: String, val content: String) {
    val sourceFile: String get() = relativePath.substringAfterLast('/')
    val folderBreadcrumb: String
        get() = relativePath.substringBeforeLast('/', missingDelimiterValue = "").trim('/', '.')
}

/** A ranked chunk plus the raw scores that produced its rank, kept for the `Why` line and for tests. */
data class SearchHit(
    val chunk: KnowledgeChunk,
    val bm25Score: Double,
    val denseScore: Double,
    val rrfScore: Double,
    /** RRF normalised to 0..1 so it is comparable with the gate's axis scores. */
    val score: Double
)
