package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatConversationSummary
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.meeting.MetadataEdit
import com.kiku.pipeline.meeting.TitleTopicExtractor
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Local conversation storage (ADR-0029).
 *
 * Each conversation is an append-only JSONL journal under one canonical root. A message, its citations and a
 * checksum footer are fsynced as one transaction before generation starts, so a restart can show an interrupted
 * answer and offer a retry. Normal reads retain PENDING; [recoverInterrupted] is the explicit process-start
 * recovery. The store never deletes a conversation on its own: [delete] exists only for an explicit caller.
 */
class ChatStore(
    root: File,
    private val ids: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val files = ChatFiles(root)

    @Synchronized
    fun create(
        scope: ChatScope,
        scopeRevision: String,
        title: String,
        atMs: Long
    ): ChatConversation {
        require(atMs >= 0) { "a conversation timestamp must not be negative" }
        val conversation = ChatConversation(
            id = ids(),
            title = singleLine(title),
            scope = scope,
            scopeRevision = scopeRevision,
            createdAtMs = atMs,
            updatedAtMs = atMs
        )
        check(!files.exists(conversation.id)) { "conversation id is already in use" }
        check(files.replace(files.active(conversation.id), ChatJournalCodec.header(conversation) + "\n")) {
            "chat storage is unavailable"
        }
        return conversation
    }

    @Synchronized
    fun load(conversationId: String, limit: ChatReadLimit = ChatReadLimit()): ChatConversation? {
        if (!isActive(conversationId)) return null
        val read = readBounded(files.active(conversationId), limit)
        val chat = ChatJournalReplay.replay(read.lines, conversationId) ?: return null
        return chat.copy(title = files.title(conversationId) ?: chat.title, truncated = read.truncated)
    }

    @Synchronized
    fun isActive(conversationId: String): Boolean = files.isActive(conversationId)

    @Synchronized
    fun list(limit: ChatReadLimit = ChatReadLimit()): List<ChatConversationSummary> =
        summaries(limit, archived = false)

    @Synchronized
    fun listArchived(limit: ChatReadLimit = ChatReadLimit()): List<ChatConversationSummary> =
        summaries(limit, archived = true)

    private fun summaries(limit: ChatReadLimit, archived: Boolean): List<ChatConversationSummary> {
        return files.journals(archived)
            .mapNotNull { file -> runCatching { summary(file, limit) }.getOrNull() }
            .sortedWith(compareByDescending<ChatConversationSummary> { it.updatedAtMs }.thenBy { it.id })
    }

    /** Persist a question and its pending answer in one fsynced append, before any model work starts. */
    @Synchronized
    fun appendTurn(conversationId: String, user: ChatMessage, assistant: ChatMessage): Boolean {
        require(user.conversationId == conversationId) { "the question belongs to another conversation" }
        require(assistant.conversationId == conversationId) { "the answer belongs to another conversation" }
        val existing = load(conversationId) ?: return false
        val updated = existing.copy(
            updatedAtMs = maxOf(existing.updatedAtMs, user.createdAtMs, assistant.createdAtMs)
        )
        return append(
            files.active(conversationId),
            listOf(ChatJournalCodec.header(updated)) +
                ChatJournalCodec.transaction(user) + ChatJournalCodec.transaction(assistant)
        )
    }

    @Synchronized
    fun appendMessage(message: ChatMessage): Boolean {
        val existing = load(message.conversationId) ?: return false
        val updated = existing.copy(updatedAtMs = maxOf(existing.updatedAtMs, message.createdAtMs))
        return append(
            files.active(message.conversationId),
            listOf(ChatJournalCodec.header(updated)) + ChatJournalCodec.transaction(message)
        )
    }

    /** Append a replacement record for an existing message; replay keeps the latest committed transaction. */
    @Synchronized
    fun updateMessage(message: ChatMessage, limit: ChatReadLimit = ChatReadLimit()): Boolean {
        val existing = load(message.conversationId, limit) ?: return false
        if (existing.messages.none { it.id == message.id }) return false
        val updated = existing.copy(
            updatedAtMs = maxOf(existing.updatedAtMs, message.createdAtMs, message.completedAtMs ?: 0)
        )
        return append(
            files.active(message.conversationId),
            listOf(ChatJournalCodec.header(updated)) + ChatJournalCodec.transaction(message)
        )
    }

    @Synchronized
    fun setScope(
        conversationId: String,
        scope: ChatScope,
        scopeRevision: String,
        atMs: Long
    ): ChatConversation? {
        val existing = load(conversationId) ?: return null
        val updated = existing.copy(
            scope = scope,
            scopeRevision = scopeRevision,
            scopeEpoch = existing.scopeEpoch + 1,
            updatedAtMs = atMs
        )
        return if (append(files.active(conversationId), listOf(ChatJournalCodec.header(updated)))) {
            load(conversationId)
        } else {
            null
        }
    }

    /**
     * Convert assistant PENDING turns left by a previous process into retryable INTERRUPTED turns. Call once at
     * process start, before any generation begins; normal [load] calls keep live PENDING untouched.
     */
    @Synchronized
    fun recoverInterrupted(limit: ChatReadLimit = ChatReadLimit()): ChatRecovery {
        var recovered = 0
        val truncated = mutableListOf<String>()
        for (file in files.journals(archived = false)) {
            val id = file.nameWithoutExtension
            val conversation = runCatching { load(id, limit) }.getOrNull() ?: continue
            if (conversation.truncated) truncated += id
            recovered += conversation.pending().count { interrupt(it, limit) }
        }
        return ChatRecovery(recovered, truncated.distinct())
    }

    private fun ChatConversation.pending() = messages.filter {
        it.role == ChatRole.ASSISTANT && it.status == ChatMessageStatus.PENDING
    }

    private fun interrupt(message: ChatMessage, limit: ChatReadLimit): Boolean = updateMessage(
        message.copy(
            status = ChatMessageStatus.INTERRUPTED,
            completedAtMs = clock(),
            failure = ChatFailure(ChatFailureReason.INTERRUPTED, ChatFailureStage.PERSISTENCE)
        ),
        limit
    )

    /** Restoring a journal must not make a previously prepared request valid again. */
    @Synchronized
    fun archive(conversationId: String): Boolean {
        val limit = ChatReadLimit()
        val conversation = load(conversationId, limit)
        if (conversation != null && !conversation.truncated && !conversation.pending().all { interrupt(it, limit) }) {
            return false
        }
        return files.setArchived(conversationId, archive = true)
    }

    @Synchronized
    fun unarchive(conversationId: String): Boolean = files.setArchived(conversationId, archive = false)

    @Synchronized
    fun delete(conversationId: String): Boolean = files.delete(conversationId)

    @Synchronized
    fun rename(conversationId: String, title: String): Boolean {
        val edit = MetadataEdit(title, emptyList())
        return edit.error == null && files.rename(conversationId, edit.title)
    }

    @Synchronized
    fun setTags(conversationId: String, tags: List<String>): Boolean {
        val edit = MetadataEdit("Chat", tags)
        return edit.error == null && files.setTags(conversationId, edit.tags)
    }

    /** Null identifies the composer before the first conversation is opened. */
    @Synchronized
    fun draft(conversationId: String?): String = files.draft(conversationId)

    @Synchronized
    fun saveDraft(conversationId: String?, text: String): Boolean = files.saveDraft(conversationId, text)

    /** Move the unassigned composer to a newly created active chat without overwriting another draft. */
    @Synchronized
    fun attachDraft(conversationId: String): Boolean = files.attachDraft(conversationId)

    private fun summary(file: File, limit: ChatReadLimit): ChatConversationSummary? {
        val id = file.nameWithoutExtension
        val read = readBounded(file, limit)
        val conversation = ChatJournalReplay.replay(read.lines, id) ?: return null
        return ChatConversationSummary(
            id = conversation.id,
            title = files.title(id) ?: conversation.title,
            scope = conversation.scope,
            scopeRevision = conversation.scopeRevision,
            scopeEpoch = conversation.scopeEpoch,
            createdAtMs = conversation.createdAtMs,
            updatedAtMs = conversation.updatedAtMs,
            messageCount = conversation.messages.size,
            tags = files.tags(id) ?: TitleTopicExtractor.tags(conversation.messages.asSequence()
                .filter { it.status == ChatMessageStatus.ASKED }.take(40).map { it.text.take(400) }, emptySet()),
            truncated = read.truncated
        )
    }

    private data class BoundedLines(val lines: List<String>, val truncated: Boolean)

    @Suppress("LoopWithTooManyJumpStatements") // readLine is the one stop condition plus the byte/record bound
    private fun readBounded(file: File, limit: ChatReadLimit): BoundedLines {
        val lines = mutableListOf<String>()
        var bytes = 0L
        var truncated = false
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val size = line.toByteArray(Charsets.UTF_8).size + 1
                if (lines.size >= limit.maxRecords || bytes + size > limit.maxBytes) {
                    truncated = true
                    break
                }
                lines += line
                bytes += size
            }
        }
        return BoundedLines(lines, truncated)
    }

    private fun append(file: File, lines: List<String>): Boolean = runCatching {
        // Never recreate a journal if another reader archived or deleted it during preparation.
        FileChannel.open(file.toPath(), StandardOpenOption.WRITE, StandardOpenOption.APPEND).use { out ->
            val bytes = ByteBuffer.wrap(lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
            while (bytes.hasRemaining()) out.write(bytes)
            out.force(true)
        }
        true
    }.getOrDefault(false)

    private fun singleLine(title: String): String =
        title.replace(Regex("\\s+"), " ").trim().ifBlank { "New chat" }
}
