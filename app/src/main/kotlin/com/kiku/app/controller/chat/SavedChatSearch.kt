package com.kiku.app.controller.chat

import com.kiku.app.controller.LibraryHit
import com.kiku.app.controller.LibraryHits
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatCitationResolver
import com.kiku.pipeline.chat.ChatScopeResolver
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.HybridChatSearch
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Saved questions and replies are navigation targets, never substitute evidence for a meeting. */
internal class SavedChatSearch(
    private val store: ChatStore,
    sessions: SessionStore,
    notes: NotesStore,
    private val hybrid: HybridChatSearch
) {
    private val citations = ChatCitationResolver(sessions, notes)
    private val scopes = ChatScopeResolver(sessions)
    private data class Row(val hit: LibraryHit.Saved, val scope: ChatScope, val revision: String)

    /** Filter before the on-device model sees text and recheck after it yields to an archive or deletion. */
    suspend fun find(query: String, thread: String?, model: TextEmbedder?, limit: Int): LibraryHits {
        val scan = hybrid.pin()
        val ids = if (thread == null) store.list().map { it.id } else listOf(thread)
        val rows = mutableListOf<Row>()
        var partial = ids.size > CHAT_LIMIT
        for (id in ids.take(CHAT_LIMIT)) {
            currentCoroutineContext().ensureActive()
            if (appendRows(id, rows)) partial = true
            if (rows.size == ROW_LIMIT) {
                partial = true
                break
            }
        }
        val eligible = current(rows)
        val ranks = scan.rankTexts(eligible.map { it.hit.text }, query, limit, model)
        val hits = ranks.indices.map { eligible[it] }
        val fresh = current(hits).map { it.hit }
        return LibraryHits(fresh, ranks.usedSemantic, ranks.partialSemantic || partial || fresh.size < hits.size,
            canSearchMore = ranks.partialSemantic)
    }

    /** Append one conversation and report whether its journal, messages or excerpts were truncated. */
    private fun appendRows(id: String, rows: MutableList<Row>): Boolean {
        val chat = store.load(id) ?: return false
        val candidates = chat.messages.asReversed().filter {
            it.status == ChatMessageStatus.ASKED || (it.status == ChatMessageStatus.ANSWERED &&
                it.scopeEpoch == chat.scopeEpoch && it.scopeRevision == chat.scopeRevision)
        }
        val room = ROW_LIMIT - rows.size
        var partial = chat.truncated || candidates.size > room
        for (message in candidates.take(room)) {
            val excerpt = message.text.take(600)
            if (message.text.length > excerpt.length) partial = true
            val hit = LibraryHit.Saved(id, message.id, chat.title, excerpt,
                message.status == ChatMessageStatus.ANSWERED, message.citations)
            rows += Row(hit, chat.scope, chat.scopeRevision)
        }
        return partial
    }

    private fun current(rows: List<Row>): List<Row> {
        val snapshots = scopes.resolveAll(rows.filter { it.hit.answer }.map { it.scope })
        val scoped = rows.filter { row ->
            val snapshot = snapshots[row.scope]
            !row.hit.answer || (snapshot != null && row.revision == snapshot.revision &&
                row.hit.sources.all { it.meetingId in snapshot.meetingIds })
        }
        val available = citations.resolve(scoped.flatMap { it.hit.sources }.distinct())
            .filter { it.status == ChatCitationStatus.AVAILABLE }.mapTo(hashSetOf()) { it.citation }
        val active = scoped.map { it.hit.conversationId }.distinct().filter(store::isActive).toSet()
        return scoped.filter { it.hit.conversationId in active && it.hit.sources.all(available::contains) }
    }

    private companion object {
        const val ROW_LIMIT = 600
        const val CHAT_LIMIT = 100
    }
}
