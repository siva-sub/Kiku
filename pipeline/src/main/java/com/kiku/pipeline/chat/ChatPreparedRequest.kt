package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatEngineProvenance
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.query.SPEECH_CONTEXT_RULE

data class ChatHistoryEntry(val role: ChatRole, val text: String)

enum class ChatRetrievalMode {
    LEXICAL_BM25, HYBRID;

    val label: String get() = name.lowercase().replace('_', '-')
}

/**
 * What the search actually covered for this turn. [complete] is true only when the bounded scan was not
 * truncated and the prompt did not have to drop retrieved passages; history truncation is separate.
 */
data class ChatSearchReport(
    val coverage: ChatCorpusCoverage,
    val corpusRevision: String,
    val retrievalMode: ChatRetrievalMode,
    val evidenceCount: Int,
    val nearestCount: Int,
    val evidenceTruncated: Boolean,
    val historyTruncated: Boolean,
    val partialSemantic: Boolean = false
) {
    val complete: Boolean get() = coverage.complete && !evidenceTruncated && !partialSemantic
}

/**
 * A frozen egress/preview request (ADR-0029).
 *
 * The parent may show this exact object for consent and send this exact object through a gateway; it carries
 * only the bounded question, bounded history and the selected excerpts, never a whole meeting or library. The
 * scope's resolved ids and revision are frozen with it, so a provider change or a new meeting invalidates the
 * grant rather than silently changing what would be sent.
 */
data class PreparedChatRequest(
    val conversationId: String,
    val question: String,
    val scope: ChatScopeSnapshot,
    /** The conversation epoch this request was prepared under; a later scope change invalidates it. */
    val scopeEpoch: Long,
    val history: List<ChatHistoryEntry>,
    val excerpts: List<ChatCitation>,
    val search: ChatSearchReport,
    val systemPrompt: String,
    val prompt: String,
    val maxTokens: Int
) {
    val canTransmit: Boolean get() = excerpts.isNotEmpty()

    init {
        require(conversationId.isNotBlank()) { "a prepared request needs its conversation" }
        require(question.isNotBlank()) { "a prepared request needs a question" }
        require(scopeEpoch >= 0) { "a prepared request needs a valid scope epoch" }
        require(systemPrompt.isNotBlank()) { "a prepared request needs a system prompt" }
        require(prompt.isNotBlank()) { "a prepared request needs a prompt" }
        require(maxTokens > 0) { "a prepared request needs a token bound" }
    }
}

internal fun PreparedChatRequest.provenance(providerId: String?, latencyMs: Long): ChatEngineProvenance =
    ChatEngineProvenance(
        engineId = "grounded-chat-v1",
        providerId = providerId,
        latencyMs = latencyMs,
        scopeRevision = scope.revision,
        corpusRevision = search.corpusRevision,
        searchedMeetingCount = search.coverage.scannedMeetingCount,
        indexedPassageCount = search.coverage.indexedPassageCount,
        searchComplete = search.complete,
        retrievalMode = search.retrievalMode.label
    )

/** Builds the one prompt shape parsed by [ChatAnswerParser]. */
internal object ChatPromptBuilder {

    private const val SYSTEM = "You answer a reader's question only from the supplied EVIDENCE from their " +
        "meetings. Every claim must cite at least one citation id from EVIDENCE. If the evidence does not " +
        "contain the answer, return STATUS insufficient and list the nearest ids in NEAREST. Never use " +
        "outside knowledge, never invent a citation id, and never quote a source that is not listed. Reader " +
        "notes have no audio timestamp; do not attribute one. If SEARCH says incomplete, never describe the " +
        "search as the whole library.\n" +
        "Output exactly these tab-separated lines and nothing else:\n" +
        "STATUS<TAB>answered or insufficient\n" +
        "ANSWER<TAB>one short answer sentence (omit for insufficient)\n" +
        "CITES<TAB>one or more citation ids from EVIDENCE\n" +
        "NEAREST<TAB>citation ids to offer when insufficient"

    fun system(): String = SYSTEM

    fun build(
        question: String,
        history: List<ChatHistoryEntry>,
        excerpts: List<ChatCitation>,
        search: ChatSearchReport,
        cues: Map<String, String> = emptyMap()
    ): String = buildString {
        appendLine("QUESTION:")
        appendLine(question)
        appendLine()
        appendLine("HISTORY:")
        if (history.isEmpty()) appendLine("(none)") else history.forEach {
            appendLine("[${it.role.name}] ${singleLine(it.text)}")
        }
        appendLine("HISTORY: ${if (search.historyTruncated) "truncated" else "complete"}")
        appendLine()
        if (excerpts.any { it.citationId in cues }) appendLine(SPEECH_CONTEXT_RULE)
        appendLine("EVIDENCE:")
        if (excerpts.isEmpty()) appendLine("(none)") else excerpts.forEach { citation ->
            appendLine(evidence(citation))
            cues[citation.citationId]?.let { appendLine(it) }
        }
        appendLine("SEARCH: ${if (search.complete) "complete" else "incomplete"} " +
            "(indexed ${search.coverage.indexedPassageCount} passages from " +
            "${search.coverage.scannedMeetingCount}/${search.coverage.requestedMeetingCount} meetings)")
        appendLine("Answer now:")
    }

    private fun evidence(citation: ChatCitation): String = when (citation) {
        is ChatCitation.Transcript -> "[${citation.citationId}] ${citation.meetingTitle} > Transcript | " +
            "${stamp(citation.timestampMs)} | ${citation.speaker}\n${citation.excerpt}"
        is ChatCitation.ReaderNote -> "[${citation.citationId}] ${citation.meetingTitle} > Reader notes | " +
            "no audio timestamp\n${citation.excerpt}"
    }

    private fun stamp(timestampMs: Long): String =
        "%02d:%02d:%02d".format(timestampMs / 3_600_000, (timestampMs / 60_000) % 60, (timestampMs / 1_000) % 60)

    private fun singleLine(text: String): String = text.replace(Regex("\\s+"), " ").trim()
}
