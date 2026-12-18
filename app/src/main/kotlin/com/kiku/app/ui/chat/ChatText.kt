package com.kiku.app.ui.chat

import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.app.ui.formatClock
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope

/** Human scope text; a selected scope always names its size rather than implying "all". */
fun chatScopeLabel(scope: ChatScope): String = when (scope) {
    ChatScope.AllActive -> "All active meetings"
    is ChatScope.Selected -> "Selected meetings · ${scope.meetingIds.size}"
}

/** The source kind is stated explicitly: a reader note was never spoken, so it cannot be "transcript". */
fun chatCitationSourceLabel(citation: ChatCitation): String = when (citation) {
    is ChatCitation.Transcript -> "Transcript evidence"
    is ChatCitation.ReaderNote -> "Reader note"
}

/** A transcript citation points at real audio time; a reader note never invents one. */
fun chatCitationLocation(citation: ChatCitation): String = when (citation) {
    is ChatCitation.Transcript -> "${formatClock(citation.timestampMs)} · ${citation.speaker}"
    is ChatCitation.ReaderNote -> "no audio timestamp"
}

/** Seek is offered only when the cited meeting actually kept audio to seek in. */
fun chatCitationCanSeek(citation: ChatCitation, meetings: List<ChatMeetingChoice>): Boolean =
    citation is ChatCitation.Transcript && meetings.any { it.id == citation.meetingId && it.hasAudio }

/** Human failure text. The enum is the diagnostic; no prompt, transcript or exception text appears here. */
fun chatFailureLabel(failure: ChatFailure): String {
    val reason = when (failure.reason) {
        ChatFailureReason.NO_EVIDENCE -> "No evidence passed the retrieval floor"
        ChatFailureReason.MODEL_UNAVAILABLE -> "The selected chat model is unavailable"
        ChatFailureReason.INVALID_OUTPUT -> "The model's answer was not valid"
        ChatFailureReason.CITED_SOURCE_CHANGED -> "A cited source changed"
        ChatFailureReason.CITED_SOURCE_HIDDEN -> "A cited source was hidden"
        ChatFailureReason.CITED_SOURCE_UNAVAILABLE -> "A cited source was deleted or unavailable"
        ChatFailureReason.SCOPE_CHANGED -> "The meeting scope changed; ask again"
        ChatFailureReason.CANCELLED -> "The answer was cancelled"
        ChatFailureReason.TIMED_OUT -> "The answer timed out"
        ChatFailureReason.INTERRUPTED -> "Kiku restarted before the answer finished"
        ChatFailureReason.INVALID_QUESTION -> "The question was empty"
        ChatFailureReason.CONVERSATION_NOT_FOUND -> "This conversation no longer exists"
        ChatFailureReason.MESSAGE_NOT_FOUND -> "That answer no longer exists"
        ChatFailureReason.MESSAGE_NOT_PENDING -> "That answer is no longer pending"
        ChatFailureReason.MESSAGE_NOT_RETRYABLE -> "This answer cannot be retried"
        ChatFailureReason.STORE_FAILURE -> "The local chat store failed"
    }
    val stage = when (failure.stage) {
        ChatFailureStage.PREPARATION -> "preparing the request"
        ChatFailureStage.RETRIEVAL -> "searching the meetings"
        ChatFailureStage.GENERATION -> "generating the answer"
        ChatFailureStage.VALIDATION -> "checking the citations"
        ChatFailureStage.PERSISTENCE -> "saving the answer"
    }
    return "$reason while $stage."
}

/** The sentence shown under an assistant message; null means the answer itself is the content. */
fun chatStatusLabel(status: ChatMessageStatus, failure: ChatFailure?): String? = when (status) {
    ChatMessageStatus.PENDING -> "Searching the selected meetings and writing an answer…"
    ChatMessageStatus.INSUFFICIENT -> failure?.let(::chatFailureLabel)
        ?: "Not enough evidence in the selected meetings."
    ChatMessageStatus.MODEL_UNAVAILABLE -> failure?.let(::chatFailureLabel)
        ?: "The selected chat model is unavailable."
    ChatMessageStatus.CANCELLED -> failure?.let(::chatFailureLabel) ?: "The answer was cancelled."
    ChatMessageStatus.TIMED_OUT -> failure?.let(::chatFailureLabel) ?: "The answer timed out."
    ChatMessageStatus.INTERRUPTED -> failure?.let(::chatFailureLabel)
        ?: "Kiku restarted before the answer finished."
    ChatMessageStatus.FAILED -> failure?.let(::chatFailureLabel) ?: "The answer failed."
    ChatMessageStatus.ASKED, ChatMessageStatus.ANSWERED -> null
}

/** Retry is offered only for a saved assistant turn that did not answer. */
fun chatMessageCanRetry(status: ChatMessageStatus): Boolean = status == ChatMessageStatus.INSUFFICIENT ||
    status == ChatMessageStatus.MODEL_UNAVAILABLE ||
    status == ChatMessageStatus.CANCELLED ||
    status == ChatMessageStatus.TIMED_OUT ||
    status == ChatMessageStatus.INTERRUPTED ||
    status == ChatMessageStatus.FAILED

/** The current meeting choices a scope reads: every active meeting, or the exact selected ids. */
fun selectedMeetings(scope: ChatScope, meetings: List<ChatMeetingChoice>): List<ChatMeetingChoice> = when (scope) {
    ChatScope.AllActive -> meetings
    is ChatScope.Selected -> meetings.filter { it.id in scope.meetingIds }
}
