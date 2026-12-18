package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatMessage

/**
 * One prepared chat turn. [request] is already frozen; [assistantMessage] is PENDING until [GroundedChatEngine]
 * answers or the caller completes a cloud exchange. [nearest] is the below-floor fallback used when the model
 * has no evidence, never presented as proof.
 */
data class ChatTurn(
    val request: PreparedChatRequest,
    val userMessage: ChatMessage,
    val assistantMessage: ChatMessage,
    val nearest: List<ChatCitation> = emptyList()
)

/** Every way starting or finishing a chat turn can end. Failures are typed and content-free. */
sealed interface ChatTurnResult {
    /** The question and pending answer are durable; the caller must answer or explicitly complete/cancel it. */
    data class Started(val turn: ChatTurn) : ChatTurnResult

    /** The turn is durable and in a terminal state (answered, insufficient, unavailable, cancelled...). */
    data class Finished(val turn: ChatTurn) : ChatTurnResult

    data class Rejected(
        val failure: ChatFailure,
        val expectedScopeRevision: String? = null,
        val actualScopeRevision: String? = null
    ) : ChatTurnResult
}
