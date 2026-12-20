package com.kiku.app.controller

import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatConversationSummary
import com.kiku.core.chat.ChatScope

/** A meeting the reader may include in a selected chat scope. [hasAudio] is true only when the meeting kept a
 * playable audio file, so a transcript citation can offer a seek instead of a dead control. */
data class ChatMeetingChoice(val id: String, val title: String, val hasAudio: Boolean = false)

/** Transient on-device progress; only a validated answer carries generated text. */
enum class ChatProgress { READING, WRITING, CHECKING }

/**
 * The library-chat projection the UI receives. The controller owns persistence and generation; this type only
 * carries what a screen needs, so Compose never reaches into [com.kiku.pipeline.chat.ChatStore] or a model lease.
 *
 * [scope] is the conversation's current scope when one is open, otherwise the scope the next conversation will
 * use. [meetings] lists only active meetings (Trash and hidden turns are excluded by the controller).
 * [modelName] is the selected CHAT provider's display name; null means no chat model has been selected, never a
 * guessed default.
 */
data class ChatUiState(
    val conversations: List<ChatConversationSummary> = emptyList(),
    val current: ChatConversation? = null,
    val scope: ChatScope = ChatScope.AllActive,
    val meetings: List<ChatMeetingChoice> = emptyList(),
    val modelName: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
    val archivedConversations: List<ChatConversationSummary> = emptyList(),
    /** The unsent composer for [current], or the initial composer when no conversation is open. */
    val draft: String = "",
    /** End input for the departing composer before its final flush or removal. */
    val switching: Boolean = false,
    val progress: ChatProgress? = null
)
