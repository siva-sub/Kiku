package com.kiku.app.controller.chat

import com.kiku.app.controller.ReaderNotesSaver
import com.kiku.pipeline.chat.ChatStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * The initial composer has no id. When leaving it, atomically attach its text to a real, selectable
 * conversation without ever recording a question. All suspending operations run on the chat IO worker.
 */
internal class LibraryChatDrafts(
    private val store: ChatStore,
    scope: CoroutineScope,
    onFailure: (Throwable) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    // Empty is not a legal journal id, so the initial composer cannot collide with a saved chat.
    private val saver = ReaderNotesSaver(scope, { key, text ->
        check(store.saveDraft(key.ifEmpty { null }, text)) { "Chat draft could not be saved" }
    }, onFailure, dispatcher = dispatcher)

    fun save(id: String?, text: String) = saver.save(id.orEmpty(), text)

    fun text(id: String?): String = saver.pendingText(id.orEmpty()) ?: store.draft(id)

    fun discard(id: String) = saver.discard(id)

    suspend fun flush(id: String) = saver.flush(id)

    suspend fun flush() = saver.flushAll()

    /** Returns the new id only if an unsaved composer needed a home. */
    suspend fun beforeSwitch(id: String?, create: () -> String): String? {
        saver.flush(id.orEmpty())
        if (id != null || store.draft(null).isEmpty()) return null
        val created = create()
        check(store.attachDraft(created)) { "Chat draft could not be moved" }
        return created
    }

    /** Never erase a different question typed after send, or drafts of other conversations. */
    suspend fun accepted(id: String, question: String) {
        saver.flush(id)
        if (store.draft(id).trim() == question) {
            check(store.saveDraft(id, "")) { "Sent draft could not be cleared" }
        }
    }
}
