package com.kiku.ml.text

/** What a text provider can actually do. Callers branch on this instead of assuming GBNF support. */
enum class GrammarSupport {
    /** The provider constrains decoding with the request's GBNF grammar. */
    GBNF,

    /** The provider cannot honour a grammar; callers must use their own parser. */
    NONE,
}

/**
 * An explicit capability declaration. The remote OpenAI-compatible path uses [GrammarSupport.NONE] because
 * not every endpoint accepts GBNF; the local llama runtime uses [GrammarSupport.GBNF]. A provider never
 * claims a constraint it does not enforce.
 */
data class TextCapabilities(
    val grammar: GrammarSupport,
    val systemPrompt: Boolean,
    val streaming: Boolean,
    val typedSummary: Boolean,
)

/**
 * One chunk of transcript text with the utterance ids it came from. The ids are the coarse citation the
 * summary adapter attaches; the system summariser never invents finer provenance than the chunk it read.
 */
data class SummaryChunk(
    val text: String,
    val utteranceIds: List<String>,
) {
    init {
        require(text.isNotBlank()) { "summary chunk text must not be blank" }
        require(utteranceIds.isNotEmpty()) { "summary chunk needs at least one utterance id" }
        require(utteranceIds.none { it.isBlank() }) { "utterance ids must not be blank" }
        require(utteranceIds.size == utteranceIds.toSet().size) { "utterance ids must be unique" }
    }
}

/**
 * The system model's answer for one chunk: summary text only, plus the chunk's own utterance ids as coarse
 * citations. It carries no action items, owners or due dates — the summarisation API cannot produce them,
 * and a note must never show an owner the model guessed.
 */
data class SystemSummary(
    val text: String,
    val citedUtteranceIds: List<String>,
    val providerId: String,
    val rung: String,
    val durationMs: Long,
    /** The only note section this rung may populate. */
    val section: String = SUMMARY_SECTION,
    /** A factual summary bullet, never an action with an owner the API guessed. */
    val bulletKind: String = FACT_BULLET_KIND,
) {
    init {
        require(text.isNotBlank()) { "system summary must not be blank" }
        require(citedUtteranceIds.isNotEmpty()) { "a summary must cite its source chunk" }
    }

    companion object {
        /** The value the notes file records in `x_kiku_notes_engine` for this rung. */
        const val MLKIT_SUMMARY_RUNG = "mlkit-summary"
        const val SUMMARY_SECTION = "Summary"
        const val FACT_BULLET_KIND = "FACT"
    }
}

/**
 * A provider that answers with one factual Summary for a supplied chunk. Separate from [TextGenerator]
 * because the ML Kit summarisation API has no grammar and no action-item schema; forcing it through a
 * grammar-shaped request only produces a permanently rejecting first rung.
 */
interface SystemSummarizer : AutoCloseable {
    val summaryRung: String
    val capabilities: TextCapabilities

    suspend fun summarize(
        chunk: SummaryChunk,
        deadlineMs: Long = 60_000,
    ): SystemSummary
}
