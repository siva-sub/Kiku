package com.kiku.core.chat

/** Who wrote a persisted chat message. */
enum class ChatRole { USER, ASSISTANT }

/**
 * A message's durable state. [PENDING] is written before generation so a crash leaves an explicit unfinished
 * turn instead of a disappearing question. Normal reloads keep it PENDING; an explicit process-start recovery
 * turns only abandoned turns into [INTERRUPTED], which the reader can retry.
 */
enum class ChatMessageStatus {
    ASKED,
    PENDING,
    ANSWERED,
    INSUFFICIENT,
    MODEL_UNAVAILABLE,
    CANCELLED,
    TIMED_OUT,
    INTERRUPTED,
    FAILED
}

/**
 * Content-free reasons a chat turn did not answer. The enum is the diagnostic: transcript text, prompts, model
 * output and exception messages never enter it.
 */
enum class ChatFailureReason {
    NO_EVIDENCE,
    MODEL_UNAVAILABLE,
    INVALID_OUTPUT,
    CITED_SOURCE_CHANGED,
    CITED_SOURCE_HIDDEN,
    CITED_SOURCE_UNAVAILABLE,
    SCOPE_CHANGED,
    CANCELLED,
    TIMED_OUT,
    INTERRUPTED,
    INVALID_QUESTION,
    CONVERSATION_NOT_FOUND,
    MESSAGE_NOT_FOUND,
    MESSAGE_NOT_RETRYABLE,
    MESSAGE_NOT_PENDING,
    STORE_FAILURE
}

/** Where a failure happened, so a status line can name the stage without quoting user content. */
enum class ChatFailureStage { PREPARATION, RETRIEVAL, GENERATION, VALIDATION, PERSISTENCE }

data class ChatFailure(val reason: ChatFailureReason, val stage: ChatFailureStage)

/**
 * What produced an answer and how complete its search was (ADR-0029). Persisted with the message so a reader
 * can see the engine, the scope revision, and whether the library scan or prompt was bounded.
 */
data class ChatEngineProvenance(
    val engineId: String,
    val providerId: String?,
    val latencyMs: Long,
    val scopeRevision: String,
    val corpusRevision: String,
    val searchedMeetingCount: Int,
    val indexedPassageCount: Int,
    val searchComplete: Boolean,
    val retrievalMode: String
)

/**
 * One persisted chat message. [text] is what the reader sees; an assistant answer's supporting passages are in
 * [citations]. A failed or insufficient turn carries a [failure] and never a fabricated answer.
 */
data class ChatMessage(
    val id: String,
    val conversationId: String,
    val role: ChatRole,
    val text: String,
    val status: ChatMessageStatus,
    val createdAtMs: Long,
    val completedAtMs: Long? = null,
    val citations: List<ChatCitation> = emptyList(),
    val engine: ChatEngineProvenance? = null,
    val failure: ChatFailure? = null,
    /** Set on a retry message so the failed turn it replaces remains visible. */
    val retryOfMessageId: String? = null,
    /**
     * The scope revision this message was created under. History from an older epoch is never fed into a new
     * scope's request; the visible message stays in the conversation. Null is legacy data and is excluded from
     * model context.
     */
    val scopeRevision: String? = null,
    /** The conversation's scope epoch when this message was written; older epochs never enter new context. */
    val scopeEpoch: Long? = null
) {
    init {
        require(id.isNotBlank()) { "a message needs an id" }
        require(conversationId.isNotBlank()) { "a message needs its conversation" }
        require((role == ChatRole.USER && status == ChatMessageStatus.ASKED) ||
            (role == ChatRole.ASSISTANT && status != ChatMessageStatus.ASKED)) {
            "ASKED belongs to the reader's question; an assistant message has an answer state"
        }
        require(role == ChatRole.ASSISTANT || failure == null) { "only an answer can fail" }
        require(role == ChatRole.ASSISTANT || citations.isEmpty()) { "only an answer carries citations" }
        require(status != ChatMessageStatus.ANSWERED || citations.isNotEmpty()) {
            "an answered message must carry at least one citation"
        }
    }
}

/** A conversation and its locally persisted messages, in order. */
data class ChatConversation(
    val id: String,
    val title: String,
    val scope: ChatScope,
    val scopeRevision: String,
    /** Incremented by an explicit scope change; history from an older epoch is not request context. */
    val scopeEpoch: Long = 0,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val messages: List<ChatMessage> = emptyList(),
    /** True when a bounded journal read stopped before the end; the visible messages are a prefix. */
    val truncated: Boolean = false
) {
    init {
        require(id.isNotBlank()) { "a conversation needs an id" }
        require(title.isNotBlank()) { "a conversation needs a title" }
        require(scopeRevision.isNotBlank()) { "a conversation needs its scope revision" }
    }
}

/** List-row shape: enough to choose a conversation without loading every message. */
data class ChatConversationSummary(
    val id: String,
    val title: String,
    val scope: ChatScope,
    val scopeRevision: String,
    val scopeEpoch: Long,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val messageCount: Int,
    /** True when listing hit the journal read bound before the end. */
    val truncated: Boolean = false,
    /** Derived locally from questions only, never assistant guesses. */
    val tags: List<String> = emptyList()
)
