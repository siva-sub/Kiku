package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationResolution
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatPreparedCheck
import com.kiku.core.chat.ChatScope
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * The local meeting-library answer loop (ADR-0029).
 *
 * `prepare` freezes the scope, bounded history and bounded excerpts into a [PreparedChatRequest] and durably
 * writes the question plus a pending answer. `answer` runs the injected [TextGenerator] and validates every
 * citation against that frozen set; `complete` is the same validation for a parent-owned cloud transport, so
 * both paths persist the same provenance. No evidence becomes an honest insufficient turn without a model call.
 */
class GroundedChatEngine(
    private val conversations: ChatStore,
    sessions: SessionStore,
    notes: NotesStore,
    private val generator: TextGenerator,
    private val budget: ChatBudget = ChatBudget(),
    corpusLimits: ChatCorpusLimits = ChatCorpusLimits(),
    messageIds: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = System::currentTimeMillis
) {

    private val scopeResolver = ChatScopeResolver(sessions)
    private val preparer = ChatTurnPreparer(
        conversations = conversations,
        sessions = sessions,
        notes = notes,
        budget = budget,
        corpusLimits = corpusLimits,
        messageIds = messageIds,
        clock = clock
    )
    private val citationResolver = ChatCitationResolver(sessions, notes)
    private val preparedValidator = ChatPreparedValidator(conversations, scopeResolver, citationResolver)

    fun createConversation(scope: ChatScope, title: String = "New chat"): ChatConversation =
        createConversation(scope, title, clock())

    fun createConversation(scope: ChatScope, title: String, atMs: Long): ChatConversation {
        val snapshot = scopeResolver.resolve(scope)
        return conversations.create(scope, snapshot.revision, title, atMs)
    }

    fun setScope(conversationId: String, scope: ChatScope): ChatScopeSnapshot? =
        setScope(conversationId, scope, clock())

    fun setScope(conversationId: String, scope: ChatScope, atMs: Long): ChatScopeSnapshot? {
        val snapshot = scopeResolver.resolve(scope)
        return runCatching {
            conversations.setScope(conversationId, scope, snapshot.revision, atMs)
        }.getOrNull()?.let { snapshot }
    }

    /** Explicit UI refresh for an all-active scope after the library gained a meeting. */
    fun refreshScope(conversationId: String): ChatScopeSnapshot? = runCatching {
        val conversation = conversations.load(conversationId) ?: return@runCatching null
        setScope(conversationId, conversation.scope)
    }.getOrNull()

    /** Pre-consent / pre-transmit check; call again immediately before sending. */
    fun validatePrepared(turn: ChatTurn, limit: ChatReadLimit = ChatReadLimit()): ChatPreparedCheck =
        preparedValidator.validate(turn, limit)

    fun prepare(conversationId: String, question: String): ChatTurnResult =
        preparer.prepare(conversationId, question, clock())

    fun prepare(conversationId: String, question: String, atMs: Long): ChatTurnResult =
        preparer.prepare(conversationId, question, atMs)

    /**
     * Prepare a retry without generating. The production controller owns consent, grammar and transmission, so
     * it must get the frozen request back instead of letting [retry] call the injected generator directly.
     */
    fun prepareRetry(conversationId: String, assistantMessageId: String): ChatTurnResult =
        preparer.prepareRetry(conversationId, assistantMessageId, clock())

    fun prepareRetry(conversationId: String, assistantMessageId: String, atMs: Long): ChatTurnResult =
        preparer.prepareRetry(conversationId, assistantMessageId, atMs)

    /** Prepare on the caller’s worker with optional local retrieval before journaling a pending turn. */
    suspend fun prepareWithSearch(
        conversationId: String, question: String, search: HybridChatSearch, embedder: TextEmbedder?
    ): ChatTurnResult = preparer.prepare(conversationId, question, clock()) { corpus, query ->
        search.search(corpus, query, budget.retrievalLimit, budget.bm25Floor, embedder)
    }

    /** Rebuild the scoped corpus and retrieve again using the original question, never the failed answer. */
    suspend fun prepareRetryWithSearch(
        conversationId: String, assistantMessageId: String, search: HybridChatSearch, embedder: TextEmbedder?
    ): ChatTurnResult = preparer.prepareRetry(conversationId, assistantMessageId, clock()) { corpus, query ->
        search.search(corpus, query, budget.retrievalLimit, budget.bm25Floor, embedder)
    }

    suspend fun ask(conversationId: String, question: String): ChatTurnResult =
        ask(conversationId, question, clock())

    suspend fun ask(conversationId: String, question: String, atMs: Long): ChatTurnResult =
        when (val prepared = prepare(conversationId, question, atMs)) {
            is ChatTurnResult.Started -> answer(prepared.turn)
            else -> prepared
        }

    suspend fun retry(conversationId: String, assistantMessageId: String): ChatTurnResult =
        retry(conversationId, assistantMessageId, clock())

    suspend fun retry(conversationId: String, assistantMessageId: String, atMs: Long): ChatTurnResult =
        when (val prepared = preparer.prepareRetry(conversationId, assistantMessageId, atMs)) {
            is ChatTurnResult.Started -> answer(prepared.turn)
            else -> prepared
        }

    @Suppress("TooGenericExceptionCaught", "SwallowedException", "ReturnCount")
    suspend fun answer(turn: ChatTurn, deadlineMs: Long = budget.deadlineMs): ChatTurnResult {
        if (turn.assistantMessage.status != ChatMessageStatus.PENDING) return ChatTurnResult.Finished(turn)
        when (val check = validatePrepared(turn)) {
            is ChatPreparedCheck.Rejected -> return fail(turn, check.failure)
            ChatPreparedCheck.Ready -> Unit
        }
        val generated = try {
            withTimeoutOrNull(deadlineMs) {
                val input = budget.generationRequest(turn.request.systemPrompt, turn.request.prompt)
                generator.generate(input.copy(deadlineMs = deadlineMs))
            }
        } catch (cancelled: CancellationException) {
            persist(turn, cancelled(turn))
            throw cancelled
        } catch (_: Exception) {
            return fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE, ChatFailureStage.GENERATION))
        }
        if (generated == null) {
            return fail(turn, ChatFailure(ChatFailureReason.TIMED_OUT, ChatFailureStage.GENERATION))
        }
        if (!generated.complete || generated.text.isBlank()) {
            return fail(turn, ChatFailure(ChatFailureReason.INVALID_OUTPUT, ChatFailureStage.VALIDATION))
        }
        val provider = generated.providerId.ifBlank { generator.providerId }
        return complete(turn, generated.text, provider, generated.durationMs)
    }

    /**
     * Validate and persist a model answer produced by the parent's transport. The caller must have consented to
     * the exact [PreparedChatRequest] in [turn]; this method only accepts citation ids that request supplied.
     */
    fun complete(turn: ChatTurn, rawText: String, providerId: String, latencyMs: Long): ChatTurnResult {
        if (turn.assistantMessage.status != ChatMessageStatus.PENDING) return ChatTurnResult.Finished(turn)
        when (val check = validatePrepared(turn)) {
            is ChatPreparedCheck.Rejected -> return fail(turn, check.failure, providerId)
            ChatPreparedCheck.Ready -> Unit
        }
        val allowed = turn.request.excerpts.mapTo(mutableSetOf()) { it.citationId }
        return when (val parsed = ChatAnswerParser.parse(rawText, allowed)) {
            is ChatParsed.Malformed ->
                fail(turn, ChatFailure(ChatFailureReason.INVALID_OUTPUT, ChatFailureStage.VALIDATION),
                    providerId)
            is ChatParsed.Insufficient -> {
                val nearest = parsed.nearestCitationIds.mapNotNull { id ->
                    turn.request.excerpts.firstOrNull { it.citationId == id }
                }
                finishInsufficient(turn, ChatFailureReason.NO_EVIDENCE, ChatFailureStage.RETRIEVAL,
                    safeNearest(nearest.ifEmpty { turn.nearest }), providerId, latencyMs)
            }
            is ChatParsed.Answered -> answered(turn, parsed, providerId, latencyMs)
        }
    }

    fun fail(turn: ChatTurn, failure: ChatFailure): ChatTurnResult =
        fail(turn, failure, generator.providerId)

    fun fail(turn: ChatTurn, failure: ChatFailure, providerId: String?): ChatTurnResult {
        if (turn.assistantMessage.status != ChatMessageStatus.PENDING) return ChatTurnResult.Finished(turn)
        val status = when (failure.reason) {
            ChatFailureReason.MODEL_UNAVAILABLE -> ChatMessageStatus.MODEL_UNAVAILABLE
            ChatFailureReason.CANCELLED -> ChatMessageStatus.CANCELLED
            ChatFailureReason.TIMED_OUT -> ChatMessageStatus.TIMED_OUT
            ChatFailureReason.SCOPE_CHANGED -> ChatMessageStatus.CANCELLED
            ChatFailureReason.NO_EVIDENCE,
            ChatFailureReason.CITED_SOURCE_CHANGED,
            ChatFailureReason.CITED_SOURCE_HIDDEN,
            ChatFailureReason.CITED_SOURCE_UNAVAILABLE -> ChatMessageStatus.INSUFFICIENT
            else -> ChatMessageStatus.FAILED
        }
        val citations = if (status == ChatMessageStatus.INSUFFICIENT) safeNearest(turn.nearest) else emptyList()
        val message = turn.assistantMessage.copy(
            status = status,
            text = "",
            completedAtMs = clock(),
            citations = citations,
            failure = failure,
            engine = turn.request.provenance(providerId, 0)
        )
        return persist(turn, message)
    }

    fun cancel(turn: ChatTurn): ChatTurnResult =
        fail(turn, ChatFailure(ChatFailureReason.CANCELLED, ChatFailureStage.GENERATION))

    fun resolveCitations(citations: List<ChatCitation>): List<ChatCitationResolution> =
        citationResolver.resolve(citations)

    private fun answered(
        turn: ChatTurn,
        parsed: ChatParsed.Answered,
        providerId: String,
        latencyMs: Long
    ): ChatTurnResult {
        val cited = parsed.citationIds.mapNotNull { id ->
            turn.request.excerpts.firstOrNull { it.citationId == id }
        }
        if (cited.size != parsed.citationIds.size) {
            return fail(turn, ChatFailure(ChatFailureReason.INVALID_OUTPUT, ChatFailureStage.VALIDATION),
                providerId)
        }
        val broken = citationResolver.resolve(cited).firstOrNull { it.status != ChatCitationStatus.AVAILABLE }
        if (broken != null) {
            val reason = when (broken.status) {
                ChatCitationStatus.CHANGED -> ChatFailureReason.CITED_SOURCE_CHANGED
                ChatCitationStatus.HIDDEN -> ChatFailureReason.CITED_SOURCE_HIDDEN
                ChatCitationStatus.UNAVAILABLE -> ChatFailureReason.CITED_SOURCE_UNAVAILABLE
                ChatCitationStatus.AVAILABLE -> ChatFailureReason.INVALID_OUTPUT
            }
            return finishInsufficient(turn, reason, ChatFailureStage.VALIDATION, safeNearest(turn.nearest),
                providerId, latencyMs)
        }
        val message = turn.assistantMessage.copy(
            status = ChatMessageStatus.ANSWERED,
            text = parsed.text.trim().take(budget.maxAnswerChars),
            completedAtMs = clock(),
            citations = cited,
            failure = null,
            engine = turn.request.provenance(providerId, latencyMs)
        )
        return persist(turn, message)
    }

    private fun finishInsufficient(
        turn: ChatTurn,
        reason: ChatFailureReason,
        stage: ChatFailureStage,
        citations: List<ChatCitation>,
        providerId: String?,
        latencyMs: Long
    ): ChatTurnResult {
        val message = turn.assistantMessage.copy(
            status = ChatMessageStatus.INSUFFICIENT,
            text = "",
            completedAtMs = clock(),
            citations = safeNearest(citations),
            failure = ChatFailure(reason, stage),
            engine = turn.request.provenance(providerId, latencyMs)
        )
        return persist(turn, message)
    }

    private fun cancelled(turn: ChatTurn): ChatMessage = turn.assistantMessage.copy(
        status = ChatMessageStatus.CANCELLED,
        text = "",
        completedAtMs = clock(),
        failure = ChatFailure(ChatFailureReason.CANCELLED, ChatFailureStage.GENERATION),
        engine = turn.request.provenance(generator.providerId, 0)
    )

    private fun safeNearest(citations: List<ChatCitation>): List<ChatCitation> =
        citationResolver.resolve(citations.distinctBy { it.citationId })
            .filter { it.status == ChatCitationStatus.AVAILABLE }
            .map { it.citation }

    private fun persist(turn: ChatTurn, message: ChatMessage): ChatTurnResult =
        if (conversations.updateMessage(message)) {
            ChatTurnResult.Finished(turn.copy(assistantMessage = message))
        } else {
            ChatTurnResult.Rejected(
                ChatFailure(ChatFailureReason.STORE_FAILURE, ChatFailureStage.PERSISTENCE)
            )
        }
}
