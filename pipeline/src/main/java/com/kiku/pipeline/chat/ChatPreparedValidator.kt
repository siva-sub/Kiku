package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatPreparedCheck

/**
 * The pre-consent / pre-transmit gate for a frozen chat request. It is deliberately synchronous and re-reads the
 * store: the parent can call it immediately before showing consent and again immediately before sending, with
 * source mutations serialized around the second call.
 */
internal class ChatPreparedValidator(
    private val conversations: ChatStore,
    private val scopeResolver: ChatScopeResolver,
    private val citationResolver: ChatCitationResolver
) {

    @Suppress("ReturnCount") // each rejection is a named, content-free gate
    fun validate(turn: ChatTurn, limit: ChatReadLimit = ChatReadLimit()): ChatPreparedCheck {
        if (turn.assistantMessage.status != ChatMessageStatus.PENDING ||
            turn.assistantMessage.conversationId != turn.request.conversationId) {
            return rejected(ChatFailureReason.MESSAGE_NOT_PENDING, ChatFailureStage.PREPARATION)
        }
        val conversation = runCatching { conversations.load(turn.request.conversationId, limit) }.getOrNull()
            ?: return rejected(ChatFailureReason.CONVERSATION_NOT_FOUND, ChatFailureStage.PREPARATION)
        if (conversation.truncated) {
            return rejected(ChatFailureReason.STORE_FAILURE, ChatFailureStage.PREPARATION)
        }
        val pending = conversation.messages.firstOrNull { it.id == turn.assistantMessage.id }
        if (pending == null || pending.status != ChatMessageStatus.PENDING) {
            return rejected(ChatFailureReason.MESSAGE_NOT_PENDING, ChatFailureStage.PREPARATION)
        }
        if (conversation.scopeEpoch != turn.request.scopeEpoch ||
            conversation.scopeRevision != turn.request.scope.revision) {
            return ChatPreparedCheck.Rejected(
                failure = ChatFailure(ChatFailureReason.SCOPE_CHANGED, ChatFailureStage.PREPARATION),
                expectedScopeRevision = turn.request.scope.revision,
                actualScopeRevision = conversation.scopeRevision,
                expectedScopeEpoch = turn.request.scopeEpoch,
                actualScopeEpoch = conversation.scopeEpoch
            )
        }
        val current = scopeResolver.resolve(conversation.scope)
        if (turn.request.excerpts.isEmpty()) {
            return rejected(ChatFailureReason.NO_EVIDENCE, ChatFailureStage.RETRIEVAL)
        }
        if (turn.request.excerpts.any { it.meetingId !in current.meetingIds }) {
            return rejected(ChatFailureReason.CITED_SOURCE_UNAVAILABLE, ChatFailureStage.VALIDATION)
        }
        val broken = citationResolver.resolve(turn.request.excerpts)
            .firstOrNull { it.status != ChatCitationStatus.AVAILABLE }
        if (broken != null) {
            return rejected(sourceFailure(broken.status), ChatFailureStage.VALIDATION)
        }
        if (current.revision != turn.request.scope.revision ||
            current.meetingIds.toSet() != turn.request.scope.meetingIds.toSet()) {
            return ChatPreparedCheck.Rejected(
                failure = ChatFailure(ChatFailureReason.SCOPE_CHANGED, ChatFailureStage.PREPARATION),
                expectedScopeRevision = turn.request.scope.revision,
                actualScopeRevision = current.revision,
                expectedScopeEpoch = turn.request.scopeEpoch,
                actualScopeEpoch = conversation.scopeEpoch
            )
        }
        return ChatPreparedCheck.Ready
    }

    private fun sourceFailure(status: ChatCitationStatus): ChatFailureReason = when (status) {
        ChatCitationStatus.CHANGED -> ChatFailureReason.CITED_SOURCE_CHANGED
        ChatCitationStatus.HIDDEN -> ChatFailureReason.CITED_SOURCE_HIDDEN
        ChatCitationStatus.UNAVAILABLE -> ChatFailureReason.CITED_SOURCE_UNAVAILABLE
        ChatCitationStatus.AVAILABLE -> ChatFailureReason.INVALID_OUTPUT
    }

    private fun rejected(reason: ChatFailureReason, stage: ChatFailureStage): ChatPreparedCheck.Rejected =
        ChatPreparedCheck.Rejected(ChatFailure(reason, stage))
}
