package com.kiku.app.controller

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope

enum class SearchArea { MEETINGS, CHATS, THREAD }

data class LibraryQuery(
    val text: String,
    val area: SearchArea,
    val scope: ChatScope,
    val conversationId: String? = null
) {
    init {
        require(area != SearchArea.THREAD || !conversationId.isNullOrBlank())
    }
}

sealed interface LibraryHit {
    data class Source(val citation: ChatCitation) : LibraryHit
    data class Saved(
        val conversationId: String,
        val messageId: String,
        val title: String,
        val text: String,
        val answer: Boolean,
        val sources: List<ChatCitation>
    ) : LibraryHit
}

data class LibraryHits(
    val rows: List<LibraryHit> = emptyList(),
    val semantic: Boolean = false,
    val partial: Boolean = false,
    val unavailable: Boolean = false,
    val canSearchMore: Boolean = false
)
