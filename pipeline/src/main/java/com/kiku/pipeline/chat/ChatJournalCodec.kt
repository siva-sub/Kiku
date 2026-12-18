package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatEngineProvenance
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.session.Json

/**
 * The on-disk shape of a chat conversation: one append-only JSONL file per conversation.
 *
 * Version 2 writes a message, its citations and a checksummed end record as one fsynced transaction. A crash
 * between the answer and its citations therefore leaves no committed answered message; the previous committed
 * record remains. Version 1 journals (no transaction footer) are not displayed as trusted chat history.
 */
internal object ChatJournalCodec {

    internal const val HEADER = "conversation"
    internal const val MESSAGE = "message"
    internal const val CITATION = "citation"
    internal const val MESSAGE_END = "message_end"
    internal const val JOURNAL_VERSION = "2"

    fun header(conversation: ChatConversation): String = encode(
        mapOf(
            "type" to HEADER,
            "journal_version" to JOURNAL_VERSION,
            "id" to conversation.id,
            "title" to conversation.title,
            "scope_mode" to scopeMode(conversation.scope),
            "scope_ids" to scopeIds(conversation.scope),
            "scope_revision" to conversation.scopeRevision,
            "scope_epoch" to conversation.scopeEpoch,
            "created" to conversation.createdAtMs,
            "updated" to conversation.updatedAtMs
        )
    )

    /** One complete append: message, citation records, then a count/checksum footer. */
    fun transaction(message: ChatMessage): List<String> {
        val messageLine = message(message)
        val citationLines = citations(message)
        val checksum = ChatDigest.sha256((listOf(messageLine) + citationLines).joinToString("\n"))
        return listOf(messageLine) + citationLines + listOf(
            encode(
                mapOf(
                    "type" to MESSAGE_END,
                    "conversation" to message.conversationId,
                    "message" to message.id,
                    "count" to citationLines.size,
                    "checksum" to checksum
                )
            )
        )
    }

    internal fun conversation(raw: Map<String, String?>): ChatConversation? {
        val id = raw["id"] ?: return null
        val title = raw["title"] ?: return null
        val revision = raw["scope_revision"] ?: return null
        val created = raw["created"]?.toLongOrNull() ?: return null
        val updated = raw["updated"]?.toLongOrNull() ?: created
        val scope = scope(raw["scope_mode"], Json.list(raw["scope_ids"])) ?: return null
        return ChatConversation(
            id = id,
            title = title,
            scope = scope,
            scopeRevision = revision,
            scopeEpoch = raw["scope_epoch"]?.toLongOrNull() ?: 0,
            createdAtMs = created,
            updatedAtMs = updated
        )
    }

    internal fun status(raw: Map<String, String?>): ChatMessageStatus? =
        raw["status"]?.let { runCatching { ChatMessageStatus.valueOf(it) }.getOrNull() }

    internal fun message(raw: Map<String, String?>, parsedStatus: ChatMessageStatus): ChatMessage? {
        val id = raw["id"] ?: return null
        val conversationId = raw["conversation"] ?: return null
        val role = raw["role"]?.let { runCatching { ChatRole.valueOf(it) }.getOrNull() } ?: return null
        val status = if (parsedStatus == ChatMessageStatus.ANSWERED) {
            // The answer's citations arrive on following lines; a placeholder keeps the invariant while the
            // transaction is still in flight. The checksummed footer either supplies them or rejects the update.
            ChatMessageStatus.PENDING
        } else {
            parsedStatus
        }
        val created = raw["created"]?.toLongOrNull() ?: return null
        return ChatMessage(
            id = id,
            conversationId = conversationId,
            role = role,
            text = raw["text"].orEmpty(),
            status = status,
            createdAtMs = created,
            completedAtMs = raw["completed"]?.toLongOrNull(),
            engine = engine(raw),
            failure = failure(raw),
            retryOfMessageId = raw["retry_of"],
            scopeRevision = raw["scope_revision"],
            scopeEpoch = raw["scope_epoch"]?.toLongOrNull()
        )
    }

    @Suppress("ReturnCount") // each absent field is a malformed journal line, skipped as a whole
    internal fun citation(raw: Map<String, String?>): Pair<String, ChatCitation>? {
        val messageId = raw["message"] ?: return null
        val citationId = raw["citation"] ?: return null
        val meetingId = raw["meeting"] ?: return null
        val title = raw["title"] ?: return null
        val excerpt = raw["excerpt"] ?: return null
        val hash = raw["source_hash"] ?: return null
        val parsed = when (raw["source"]) {
            "TRANSCRIPT" -> {
                val utterance = raw["utterance"] ?: return null
                val timestamp = raw["timestamp"]?.toLongOrNull() ?: return null
                ChatCitation.Transcript(
                    citationId, meetingId, title, excerpt, hash, utterance, timestamp,
                    raw["speaker"].orEmpty()
                )
            }
            "READER_NOTE" -> ChatCitation.ReaderNote(citationId, meetingId, title, excerpt, hash)
            else -> return null
        }
        return messageId to parsed
    }

    private fun message(message: ChatMessage): String = encode(
        mapOf(
            "type" to MESSAGE,
            "conversation" to message.conversationId,
            "id" to message.id,
            "role" to message.role.name,
            "status" to message.status.name,
            "created" to message.createdAtMs,
            "completed" to message.completedAtMs,
            "text" to message.text,
            "retry_of" to message.retryOfMessageId,
            "scope_revision" to message.scopeRevision,
            "scope_epoch" to message.scopeEpoch,
            "engine_id" to message.engine?.engineId,
            "engine_provider" to message.engine?.providerId,
            "engine_latency" to message.engine?.latencyMs,
            "engine_scope" to message.engine?.scopeRevision,
            "engine_corpus" to message.engine?.corpusRevision,
            "engine_meetings" to message.engine?.searchedMeetingCount,
            "engine_passages" to message.engine?.indexedPassageCount,
            "engine_complete" to message.engine?.searchComplete,
            "engine_retrieval" to message.engine?.retrievalMode,
            "failure_reason" to message.failure?.reason?.name,
            "failure_stage" to message.failure?.stage?.name
        )
    )

    private fun citations(message: ChatMessage): List<String> = message.citations.map { citation ->
        val base = mapOf(
            "type" to CITATION,
            "conversation" to message.conversationId,
            "message" to message.id,
            "citation" to citation.citationId,
            "meeting" to citation.meetingId,
            "title" to citation.meetingTitle,
            "excerpt" to citation.excerpt,
            "source_hash" to citation.sourceHash
        )
        when (citation) {
            is ChatCitation.Transcript -> encode(
                base + mapOf(
                    "source" to "TRANSCRIPT",
                    "utterance" to citation.utteranceId,
                    "timestamp" to citation.timestampMs,
                    "speaker" to citation.speaker
                )
            )
            is ChatCitation.ReaderNote -> encode(base + ("source" to "READER_NOTE"))
        }
    }

    private fun engine(raw: Map<String, String?>): ChatEngineProvenance? {
        val engineId = raw["engine_id"] ?: return null
        return ChatEngineProvenance(
            engineId = engineId,
            providerId = raw["engine_provider"],
            latencyMs = raw["engine_latency"]?.toLongOrNull() ?: 0,
            scopeRevision = raw["engine_scope"].orEmpty(),
            corpusRevision = raw["engine_corpus"].orEmpty(),
            searchedMeetingCount = raw["engine_meetings"]?.toIntOrNull() ?: 0,
            indexedPassageCount = raw["engine_passages"]?.toIntOrNull() ?: 0,
            searchComplete = raw["engine_complete"]?.toBoolean() ?: false,
            retrievalMode = raw["engine_retrieval"].orEmpty()
        )
    }

    private fun failure(raw: Map<String, String?>): ChatFailure? {
        val reason = raw["failure_reason"]?.let {
            runCatching { ChatFailureReason.valueOf(it) }.getOrNull()
        } ?: return null
        val stage = raw["failure_stage"]?.let {
            runCatching { ChatFailureStage.valueOf(it) }.getOrNull()
        } ?: return null
        return ChatFailure(reason, stage)
    }

    private fun scopeMode(scope: ChatScope): String = when (scope) {
        ChatScope.AllActive -> "ALL_ACTIVE"
        is ChatScope.Selected -> "SELECTED"
    }

    private fun scopeIds(scope: ChatScope): List<String> = when (scope) {
        ChatScope.AllActive -> emptyList()
        is ChatScope.Selected -> scope.meetingIds
    }

    private fun scope(mode: String?, ids: List<String>): ChatScope? = when (mode) {
        "ALL_ACTIVE" -> ChatScope.AllActive
        "SELECTED" -> ids.takeIf { it.isNotEmpty() }?.let(ChatScope::Selected)
        else -> null
    }

    private fun encode(fields: Map<String, Any?>): String = Json.encodeFlat(fields)
}
