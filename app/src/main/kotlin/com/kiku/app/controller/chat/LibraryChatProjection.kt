package com.kiku.app.controller.chat

import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.app.controller.useAttuneChat
import com.kiku.core.SlotName
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationResolution
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.pipeline.session.SessionStore

/**
 * The one place a conversation is turned into reader-facing state.
 *
 * Citation previews are re-resolved before projection: an available source uses the resolver's capped current
 * text, while a changed, hidden or deleted source becomes a fixed label so no removed text is silently shown.
 * A meeting choice reports audio only when a real playable file exists.
 */
internal object LibraryChatProjection {

    fun meetings(store: SessionStore): List<ChatMeetingChoice> = store.availableForAi().map { summary ->
        ChatMeetingChoice(summary.sessionId, summary.title, hasAudio(store, summary.sessionId))
    }

    fun withSanitizedCitations(
        conversation: ChatConversation,
        resolve: (List<ChatCitation>) -> List<ChatCitationResolution>
    ): ChatConversation {
        val sources = conversation.messages.flatMap { it.citations }.distinct()
        if (sources.isEmpty()) return conversation
        // A citation id can recur across answers with different source revisions.
        val resolutions = runCatching { resolve(sources).associateBy { it.citation } }.getOrNull().orEmpty()
        return conversation.copy(messages = conversation.messages.map { message ->
            message.copy(citations = message.citations.map { sanitize(it, resolutions[it]) })
        })
    }

    fun modelName(env: com.kiku.app.controller.AppEnvironment): String? {
        val descriptor = env.gateway.selected(com.kiku.pipeline.gateway.Role.CHAT)
        return when (descriptor.providerClass) {
            com.kiku.pipeline.gateway.ProviderClass.ON_DEVICE ->
                if (env.useAttuneChat()) "Attune E4B" else env.selectedPack(SlotName.NOTES)?.displayName
            else -> env.gateway.model(com.kiku.pipeline.gateway.Role.CHAT)
                ?.takeIf { it.isNotBlank() } ?: descriptor.displayName
        }
    }

    fun errorFor(failure: ChatFailure, modelName: String?): String? = when (failure.reason) {
        ChatFailureReason.NO_EVIDENCE, ChatFailureReason.CANCELLED -> null
        ChatFailureReason.SCOPE_CHANGED ->
            "The chosen scope changed; ask again to use the current library"
        ChatFailureReason.MODEL_UNAVAILABLE ->
            "Chat model unavailable: ${modelName ?: "no chat model is selected"}; your question is saved"
        ChatFailureReason.TIMED_OUT -> "Chat timed out before producing an answer; your question is saved"
        ChatFailureReason.INVALID_OUTPUT -> "The model did not return a valid grounded answer; retry is available"
        ChatFailureReason.CITED_SOURCE_CHANGED,
        ChatFailureReason.CITED_SOURCE_HIDDEN,
        ChatFailureReason.CITED_SOURCE_UNAVAILABLE ->
            "A cited source changed or is no longer available; retry to use the current library"
        ChatFailureReason.CONVERSATION_NOT_FOUND -> "This conversation no longer exists"
        ChatFailureReason.INVALID_QUESTION -> "Enter a question before sending"
        ChatFailureReason.MESSAGE_NOT_FOUND, ChatFailureReason.MESSAGE_NOT_RETRYABLE,
        ChatFailureReason.MESSAGE_NOT_PENDING -> "That answer cannot be retried"
        ChatFailureReason.INTERRUPTED -> "The previous answer was interrupted; retry is available"
        ChatFailureReason.STORE_FAILURE -> "Chat could not be saved on this device"
    }

    private fun sanitize(citation: ChatCitation, resolution: ChatCitationResolution?): ChatCitation {
        val text = when (resolution?.status) {
            ChatCitationStatus.AVAILABLE -> preview(resolution.currentExcerpt ?: citation.excerpt)
            ChatCitationStatus.CHANGED -> CHANGED
            ChatCitationStatus.HIDDEN -> HIDDEN
            ChatCitationStatus.UNAVAILABLE, null -> return when (citation) {
                is ChatCitation.Transcript -> citation.copy(
                    meetingTitle = "Unavailable meeting", speaker = "Unknown", excerpt = UNAVAILABLE
                )
                is ChatCitation.ReaderNote -> citation.copy(meetingTitle = "Unavailable meeting", excerpt = UNAVAILABLE)
            }
        }
        return when (citation) {
            is ChatCitation.Transcript -> citation.copy(excerpt = text)
            is ChatCitation.ReaderNote -> citation.copy(excerpt = text)
        }
    }

    private fun preview(text: String): String =
        text.replace(Regex("\\s+"), " ").trim().take(MAX_PREVIEW)

    private fun hasAudio(store: SessionStore, sessionId: String): Boolean =
        store.audioDirectory(sessionId).listFiles()?.any { file ->
            file.isFile && file.extension.lowercase() in AUDIO_EXTENSIONS
        } == true

    private const val MAX_PREVIEW = 600
    private const val CHANGED = "Source changed since this answer"
    private const val HIDDEN = "Source is hidden"
    private const val UNAVAILABLE = "Source is no longer available"
    private val AUDIO_EXTENSIONS = setOf("m4a", "wav")
}
