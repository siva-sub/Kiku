package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.pipeline.session.Json

/**
 * Replays one bounded journal read. Only a message whose citation count and checksum footer match is committed;
 * an interrupted answer update leaves the previous committed record visible and never surfaces an uncited
 * ANSWERED message. Every message/citation/footer record must name the same conversation as the header.
 */
internal object ChatJournalReplay {

    private class Pending(
        val messageLine: String,
        val message: ChatMessage,
        val status: ChatMessageStatus,
        val citationLines: MutableList<String> = mutableListOf(),
        val citations: MutableList<ChatCitation> = mutableListOf()
    )

    /** [expectedId] is the journal's own identity (load id or file stem); a mismatched header is not trusted. */
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements") // one pass over a hostile file
    fun replay(lines: List<String>, expectedId: String? = null): ChatConversation? {
        var conversation: ChatConversation? = null
        var conversationId: String? = null
        var versioned = false
        var pending: Pending? = null
        val messages = LinkedHashMap<String, ChatMessage>()

        for (line in lines) {
            val raw = Json.decodeFlat(line) ?: continue
            if (raw["type"] == ChatJournalCodec.HEADER) {
                val parsed = runCatching { ChatJournalCodec.conversation(raw) }.getOrNull() ?: continue
                if (expectedId != null && parsed.id != expectedId) return null
                val current = conversationId
                if (current != null && parsed.id != current) continue
                conversation = parsed
                conversationId = parsed.id
                versioned = raw["journal_version"] == ChatJournalCodec.JOURNAL_VERSION
                continue
            }
            val currentId = conversationId ?: continue
            if (!versioned) continue
            if (raw["conversation"] != currentId) continue
            when (raw["type"]) {
                ChatJournalCodec.MESSAGE -> pending = message(line, raw, currentId)
                ChatJournalCodec.CITATION -> citation(line, raw, pending)
                ChatJournalCodec.MESSAGE_END -> {
                    commit(raw, pending, currentId, messages)
                    pending = null
                }
            }
        }
        val header = conversation ?: return null
        val title = if (header.title == "New chat") {
            messages.values.firstOrNull { it.status == ChatMessageStatus.ASKED }
                ?.text?.replace(Regex("\\s+"), " ")?.trim()?.take(60)?.takeIf { it.isNotBlank() }
        } else null
        return header.copy(title = title ?: header.title, messages = messages.values.toList())
    }

    private fun message(line: String, raw: Map<String, String?>, conversationId: String): Pending? {
        val status = runCatching { ChatJournalCodec.status(raw) }.getOrNull() ?: return null
        val message = runCatching { ChatJournalCodec.message(raw, status) }.getOrNull() ?: return null
        if (message.conversationId != conversationId) return null
        return Pending(line, message, status)
    }

    private fun citation(line: String, raw: Map<String, String?>, pending: Pending?) {
        val current = pending ?: return
        val parsed = runCatching { ChatJournalCodec.citation(raw) }.getOrNull() ?: return
        val (messageId, citation) = parsed
        if (messageId != current.message.id) return
        current.citationLines += line
        current.citations += citation
    }

    @Suppress("ReturnCount") // every mismatch is a rejected line, not a fallback
    private fun commit(
        raw: Map<String, String?>,
        pending: Pending?,
        conversationId: String,
        messages: MutableMap<String, ChatMessage>
    ) {
        val current = pending ?: return
        if (raw["message"] != current.message.id) return
        val count = raw["count"]?.toIntOrNull() ?: return
        val checksum = raw["checksum"] ?: return
        val actual = ChatDigest.sha256(
            (listOf(current.messageLine) + current.citationLines).joinToString("\n")
        )
        if (count != current.citationLines.size || checksum != actual) return
        val committed = runCatching {
            current.message.copy(status = current.status, citations = current.citations.toList())
        }.getOrNull() ?: return
        if (committed.conversationId != conversationId) return
        messages[committed.id] = committed
    }
}
