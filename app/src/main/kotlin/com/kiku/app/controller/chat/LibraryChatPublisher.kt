package com.kiku.app.controller.chat

import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ChatProgress
import com.kiku.app.controller.ChatUiState
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.GroundedChatEngine

/** Builds the single [ChatUiState] projection from durable chat journals and the resolver's safe previews. */
internal class LibraryChatPublisher(
    private val env: AppEnvironment,
    private val store: ChatStore,
    private val engine: GroundedChatEngine,
    private val drafts: LibraryChatDrafts
) {
    fun publish(currentId: String?, scope: ChatScope, busy: Boolean, error: String?) {
        val summaries = runCatching { store.list() }.getOrDefault(emptyList())
        val archived = runCatching { store.listArchived() }.getOrDefault(emptyList())
        val conversation = currentId?.let { runCatching { store.load(it) }.getOrNull() }
        val projected = conversation?.let {
            LibraryChatProjection.withSanitizedCitations(it, engine::resolveCitations)
        }
        val meetings = runCatching { LibraryChatProjection.meetings(env.store) }.getOrDefault(emptyList())
        val modelName = LibraryChatProjection.modelName(env)
        env.update { snapshot ->
            snapshot.copy(chat = ChatUiState(
                conversations = summaries,
                archivedConversations = archived,
                current = projected,
                draft = drafts.text(projected?.id),
                switching = snapshot.chat.switching && snapshot.chat.current?.id == projected?.id,
                scope = projected?.scope ?: scope,
                meetings = meetings,
                modelName = modelName,
                busy = busy,
                progress = snapshot.chat.progressFor(projected, busy),
                error = error
            ))
        }
    }
}

/** Native callbacks update only this in-memory field, never reloading or mutating the journal. */
internal fun ChatUiState.withProgress(pending: ChatMessage, stage: ChatProgress, isCurrent: Boolean): ChatUiState {
    if (!isCurrent || !busy || switching) return this
    if (current.pendingReply() != pending) return this
    return copy(progress = stage)
}

/** A concurrent library refresh may keep progress only while the same turn is still pending. */
internal fun ChatUiState.progressFor(conversation: ChatConversation?, busy: Boolean): ChatProgress? {
    if (!busy || !this.busy || switching) return null
    val pending = current.pendingReply() ?: return null
    return progress?.takeIf { conversation.pendingReply() == pending }
}

private fun ChatConversation?.pendingReply(): ChatMessage? = this?.messages?.lastOrNull()?.takeIf {
    it.status == ChatMessageStatus.PENDING && it.conversationId == id
}
