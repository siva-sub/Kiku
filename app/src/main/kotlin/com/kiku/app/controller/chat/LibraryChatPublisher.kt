package com.kiku.app.controller.chat

import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ChatUiState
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
                error = error
            ))
        }
    }
}
