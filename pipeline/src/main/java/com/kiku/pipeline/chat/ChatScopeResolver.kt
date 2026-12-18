package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatScope
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionSummary

/**
 * Resolves the reader's requested scope against the live library (ADR-0029).
 *
 * [ChatScope.AllActive] freezes every live meeting in newest-first order. [ChatScope.Selected] keeps the
 * requested ids that still exist and reports the rest as excluded, so a trashed id is a named absence rather
 * than a silently empty conversation. The revision covers both the requested set and the resolved meeting
 * identities; adding or removing a live meeting therefore requires a fresh scope grant. Transcript, notes and
 * title edits do not change the grant: retrieval is rebuilt every turn and citation sources are revalidated.
 */
class ChatScopeResolver(private val sessions: SessionStore) {

    fun resolve(scope: ChatScope): ChatScopeSnapshot = resolve(scope, sessions.availableForAi())

    /** Check saved answers against one library snapshot, not one filesystem scan per conversation. */
    fun resolveAll(scopes: Collection<ChatScope>): Map<ChatScope, ChatScopeSnapshot> {
        if (scopes.isEmpty()) return emptyMap()
        val active = sessions.availableForAi()
        return scopes.distinct().associateWith { resolve(it, active) }
    }

    private fun resolve(scope: ChatScope, active: List<SessionSummary>): ChatScopeSnapshot {
        val byId = active.associateBy { it.sessionId }
        val requested = when (scope) {
            ChatScope.AllActive -> active.map { it.sessionId }
            is ChatScope.Selected -> scope.meetingIds
        }.toSet()
        val resolved = active
            .filter { it.sessionId in requested }
            .sortedWith(compareByDescending<SessionSummary> { it.startedAtMs }
                .thenBy { it.sessionId })
        val excluded = requested.filter { it !in byId }.sorted()
        val revision = ChatDigest.revision(
            "chat-scope-v1",
            when (scope) {
                ChatScope.AllActive -> "ALL_ACTIVE"
                is ChatScope.Selected -> "SELECTED"
            },
            requested.sorted().joinToString("\u001F"),
            resolved.joinToString("\u001F") { "${it.sessionId}|${it.startedAtMs}" },
            excluded.joinToString("\u001F")
        )
        return ChatScopeSnapshot(
            scope = scope,
            meetingIds = resolved.map { it.sessionId },
            excludedMeetingIds = excluded,
            revision = revision
        )
    }
}
