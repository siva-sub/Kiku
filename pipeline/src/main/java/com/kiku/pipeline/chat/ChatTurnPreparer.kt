package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore

/**
 * Turns a question into a durable pending turn and a frozen [PreparedChatRequest].
 *
 * Scope drift is refused before a message is stored. The corpus is rebuilt for every turn, so a correction is
 * reflected immediately; the request carries only bounded excerpts and history, and it says when the search or
 * prompt was incomplete. No evidence is persisted as an honest insufficient turn without calling a model.
 */
internal class ChatTurnPreparer(
    private val conversations: ChatStore,
    private val sessions: SessionStore,
    private val notes: NotesStore,
    private val budget: ChatBudget,
    private val corpusLimits: ChatCorpusLimits,
    private val messageIds: () -> String,
    private val clock: () -> Long
) {

    private val scopeResolver = ChatScopeResolver(sessions)
    private val citationResolver = ChatCitationResolver(sessions, notes)

    private fun lexical(corpus: ChatCorpus, query: String): ChatRetrieval =
        ChatSearchIndex(corpus).search(query, budget.retrievalLimit, budget.bm25Floor)

    // Inline retrieval keeps the synchronous lexical path usable without blocking on a coroutine.
    inline fun prepare(
        conversationId: String, question: String, atMs: Long,
        retrieve: (ChatCorpus, String) -> ChatRetrieval = { corpus, query -> lexical(corpus, query) }
    ): ChatTurnResult {
        val conversation = load(conversationId)
            ?: return reject(ChatFailureReason.CONVERSATION_NOT_FOUND, ChatFailureStage.PREPARATION)
        val clean = question.trim()
        if (clean.isEmpty() || clean.length > budget.maxQuestionChars) {
            return reject(ChatFailureReason.INVALID_QUESTION, ChatFailureStage.PREPARATION)
        }
        return start(conversation, clean, atMs, null, conversation.messages, retrieve = retrieve)
    }

    @Suppress("ReturnCount") // every early return is a named, content-free rejection
    inline fun prepareRetry(
        conversationId: String, assistantMessageId: String, atMs: Long,
        retrieve: (ChatCorpus, String) -> ChatRetrieval = { corpus, query -> lexical(corpus, query) }
    ): ChatTurnResult {
        val conversation = load(conversationId)
            ?: return reject(ChatFailureReason.CONVERSATION_NOT_FOUND, ChatFailureStage.PREPARATION)
        val index = conversation.messages.indexOfFirst { it.id == assistantMessageId }
        val failed = conversation.messages.getOrNull(index)
        if (failed == null || failed.role != ChatRole.ASSISTANT) {
            return reject(ChatFailureReason.MESSAGE_NOT_FOUND, ChatFailureStage.PREPARATION)
        }
        if (failed.status !in RETRYABLE) {
            return reject(ChatFailureReason.MESSAGE_NOT_RETRYABLE, ChatFailureStage.PREPARATION)
        }
        val user = conversation.messages.take(index).lastOrNull { it.role == ChatRole.USER }
            ?: return reject(ChatFailureReason.MESSAGE_NOT_FOUND, ChatFailureStage.PREPARATION)
        val userIndex = conversation.messages.indexOfFirst { it.id == user.id }
        if (userIndex < 0) return reject(ChatFailureReason.MESSAGE_NOT_FOUND, ChatFailureStage.PREPARATION)
        val question = user.text.trim()
        if (question.isEmpty() || question.length > budget.maxQuestionChars) {
            return reject(ChatFailureReason.INVALID_QUESTION, ChatFailureStage.PREPARATION)
        }
        if (!sameEpoch(failed, conversation) || !sameEpoch(user, conversation)) {
            return reject(ChatFailureReason.MESSAGE_NOT_RETRYABLE, ChatFailureStage.PREPARATION)
        }
        return start(
            conversation = conversation,
            question = question,
            atMs = atMs,
            existingUser = user,
            historySource = conversation.messages.take(userIndex),
            retryOfMessageId = failed.id,
            retrieve = retrieve
        )
    }

    private inline fun start(
        conversation: ChatConversation,
        question: String,
        atMs: Long,
        existingUser: ChatMessage?,
        historySource: List<ChatMessage>,
        retryOfMessageId: String? = null,
        retrieve: (ChatCorpus, String) -> ChatRetrieval
    ): ChatTurnResult {
        val snapshot = scopeResolver.resolve(conversation.scope)
        if (snapshot.revision != conversation.scopeRevision) {
            return ChatTurnResult.Rejected(
                failure = ChatFailure(ChatFailureReason.SCOPE_CHANGED, ChatFailureStage.PREPARATION),
                expectedScopeRevision = conversation.scopeRevision,
                actualScopeRevision = snapshot.revision
            )
        }
        val user = existingUser ?: ChatMessage(
            id = messageIds(),
            conversationId = conversation.id,
            role = ChatRole.USER,
            text = question,
            status = ChatMessageStatus.ASKED,
            createdAtMs = atMs,
            scopeRevision = snapshot.revision,
            scopeEpoch = conversation.scopeEpoch
        )
        if (user.scopeRevision != snapshot.revision || user.scopeEpoch != conversation.scopeEpoch) {
            return reject(ChatFailureReason.MESSAGE_NOT_RETRYABLE, ChatFailureStage.PREPARATION)
        }
        val corpus = ChatCorpusBuilder(sessions, notes, corpusLimits).build(snapshot)
        val retrieval = retrieve(corpus, question)
        // Retrieval may suspend across a scope switch, even a switch away and back to the same meetings.
        val current = load(conversation.id)
            ?: return reject(ChatFailureReason.CONVERSATION_NOT_FOUND, ChatFailureStage.PREPARATION)
        if (!sameEpoch(user, current) || scopeResolver.resolve(current.scope).revision != snapshot.revision) {
            return reject(ChatFailureReason.SCOPE_CHANGED, ChatFailureStage.PREPARATION)
        }
        val history = history(historySource, snapshot, conversation.scopeEpoch)
        val selection = selectExcerpts(question, history, retrieval, corpus)
        val request = PreparedChatRequest(
            conversationId = conversation.id,
            question = question,
            scope = snapshot,
            scopeEpoch = conversation.scopeEpoch,
            history = history.entries,
            excerpts = selection.excerpts,
            search = selection.search,
            systemPrompt = ChatPromptBuilder.system(),
            prompt = selection.prompt,
            maxTokens = budget.maxTokens
        )
        val pending = ChatMessage(
            id = messageIds(),
            conversationId = conversation.id,
            role = ChatRole.ASSISTANT,
            text = "",
            status = ChatMessageStatus.PENDING,
            createdAtMs = atMs,
            retryOfMessageId = retryOfMessageId,
            scopeRevision = snapshot.revision,
            scopeEpoch = conversation.scopeEpoch
        )
        return persist(request, user, pending, retrieval.nearest.map { it.citation })
    }

    private fun persist(
        request: PreparedChatRequest, user: ChatMessage, pending: ChatMessage, nearest: List<ChatCitation>
    ): ChatTurnResult {
        val assistant = if (request.excerpts.isEmpty()) {
            pending.copy(
                status = ChatMessageStatus.INSUFFICIENT,
                completedAtMs = clock(),
                citations = safeNearest(nearest),
                failure = ChatFailure(ChatFailureReason.NO_EVIDENCE, ChatFailureStage.RETRIEVAL),
                engine = request.provenance(providerId = null, latencyMs = 0)
            )
        } else pending
        val stored = if (pending.retryOfMessageId == null) {
            conversations.appendTurn(request.conversationId, user, assistant)
        } else {
            conversations.appendMessage(assistant)
        }
        if (!stored) return reject(ChatFailureReason.STORE_FAILURE, ChatFailureStage.PERSISTENCE)
        return if (assistant.status == ChatMessageStatus.PENDING) {
            ChatTurnResult.Started(ChatTurn(request, user, assistant, nearest))
        } else {
            ChatTurnResult.Finished(ChatTurn(request, user, assistant, assistant.citations))
        }
    }

    private fun safeNearest(citations: List<ChatCitation>): List<ChatCitation> =
        citationResolver.resolve(citations.distinctBy { it.citationId })
            .filter { it.status == ChatCitationStatus.AVAILABLE }
            .map { it.citation }

    private data class History(val entries: List<ChatHistoryEntry>, val truncated: Boolean)

    @Suppress("LoopWithTooManyJumpStatements") // the loop stops at the first bound it hits
    private fun history(
        messages: List<ChatMessage>,
        snapshot: ChatScopeSnapshot,
        epoch: Long
    ): History {
        val eligible = messages.filter { message -> historyEligible(message, snapshot, epoch) }
        var truncated = eligible.size > budget.maxHistoryMessages
        val kept = ArrayDeque<ChatHistoryEntry>()
        var chars = 0
        for (message in eligible.asReversed()) {
            if (kept.size >= budget.maxHistoryMessages) {
                truncated = true
                break
            }
            val remaining = budget.maxHistoryChars - chars
            if (remaining <= 0) {
                truncated = true
                break
            }
            val text = message.text.trim()
            val bounded = if (text.length > remaining) {
                truncated = true
                text.take(remaining)
            } else {
                text
            }
            kept.addFirst(ChatHistoryEntry(message.role, bounded))
            chars += bounded.length
        }
        return History(kept.toList(), truncated)
    }

    /**
     * History is context, never a second authority. Only messages from the current scope epoch are eligible, and
     * an answer is omitted when any of its citations is out of scope, hidden, changed or unavailable. The message
     * itself stays in the visible conversation; it is just never fed to a new scope's request.
     */
    @Suppress("ReturnCount") // context eligibility is a sequence of named guard clauses
    private fun historyEligible(message: ChatMessage, snapshot: ChatScopeSnapshot, epoch: Long): Boolean {
        if (message.scopeRevision != snapshot.revision || message.scopeEpoch != epoch) return false
        if (message.text.isBlank()) return false
        if (message.role == ChatRole.USER) return true
        if (message.status !in setOf(ChatMessageStatus.ANSWERED, ChatMessageStatus.INSUFFICIENT)) return false
        if (message.citations.isEmpty()) return false
        if (message.citations.any { it.meetingId !in snapshot.meetingIds }) return false
        return citationResolver.resolve(message.citations).all { it.status == ChatCitationStatus.AVAILABLE }
    }

    private data class Selection(
        val excerpts: List<ChatCitation>,
        val search: ChatSearchReport,
        val prompt: String
    )

    private fun selectExcerpts(
        question: String,
        history: History,
        retrieval: ChatRetrieval,
        corpus: ChatCorpus
    ): Selection {
        var excerpts = retrieval.hits.take(budget.maxExcerpts).map { it.citation }
        var truncated = retrieval.hits.size > excerpts.size
        val cues = corpus.passages.filter { it.context.isNotEmpty() }
            .associate { it.citation.citationId to it.context }
        while (true) {
            val search = report(corpus, retrieval, excerpts, truncated, history.truncated)
            val prompt = ChatPromptBuilder.build(question, history.entries, excerpts, search, cues)
            if (prompt.length <= budget.maxPromptChars) return Selection(excerpts, search, prompt)
            truncated = true
            if (excerpts.isEmpty()) return Selection(emptyList(), search, prompt)
            excerpts = excerpts.dropLast(1)
        }
    }

    private fun report(
        corpus: ChatCorpus,
        retrieval: ChatRetrieval,
        excerpts: List<ChatCitation>,
        truncated: Boolean,
        historyTruncated: Boolean
    ): ChatSearchReport = ChatSearchReport(
        coverage = corpus.coverage,
        corpusRevision = corpus.revision,
        retrievalMode = if (retrieval.usedSemantic) ChatRetrievalMode.HYBRID else ChatRetrievalMode.LEXICAL_BM25,
        partialSemantic = retrieval.partialSemantic,
        evidenceCount = excerpts.size,
        nearestCount = retrieval.nearest.size,
        evidenceTruncated = truncated,
        historyTruncated = historyTruncated
    )

    private fun sameEpoch(message: ChatMessage, conversation: ChatConversation): Boolean =
        message.scopeRevision == conversation.scopeRevision && message.scopeEpoch == conversation.scopeEpoch

    private fun load(conversationId: String): ChatConversation? =
        runCatching { conversations.load(conversationId) }.getOrNull()

    private fun reject(reason: ChatFailureReason, stage: ChatFailureStage): ChatTurnResult.Rejected =
        ChatTurnResult.Rejected(ChatFailure(reason, stage))

    companion object {
        private val RETRYABLE = setOf(
            ChatMessageStatus.INSUFFICIENT,
            ChatMessageStatus.MODEL_UNAVAILABLE,
            ChatMessageStatus.CANCELLED,
            ChatMessageStatus.TIMED_OUT,
            ChatMessageStatus.INTERRUPTED,
            ChatMessageStatus.FAILED
        )
    }
}
