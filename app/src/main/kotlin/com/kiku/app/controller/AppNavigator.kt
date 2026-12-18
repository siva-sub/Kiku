package com.kiku.app.controller

import android.content.Intent
import com.kiku.app.MainActivity
import com.kiku.app.controller.chat.LibraryChatActions
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatCitationResolver
import com.kiku.pipeline.session.SessionStore
import java.util.concurrent.atomic.AtomicLong

/** Publish navigation only for an active source that was actually opened, not a late or superseded load. */
internal fun AppSnapshot.withMeetingLink(
    store: SessionStore, id: String, ticket: Long, citation: ChatCitation? = null, seek: Boolean = false
): AppSnapshot {
    if (document?.id != id || !store.isActive(id)) return this
    val transcript = citation as? ChatCitation.Transcript
    val atMs = transcript?.timestampMs?.takeIf { seek && chat.meetings.any { it.id == id && it.hasAudio } }
    return copy(
        navigation = AppNavigation(ticket, AppDestination.SESSIONS, id, transcript?.utteranceId,
            showNotes = citation is ChatCitation.ReaderNote),
        audioSeek = transcript?.let { PendingAudioSeek(ticket, id, atMs, it.utteranceId) }
    )
}

/** Explicit overlay/source navigation opens Kiku, never types into another app or starts capture. */
internal class AppNavigator(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val chat: LibraryChatActions,
    private val onQuickAsk: (String) -> Unit = {}
) {
    private val tickets = AtomicLong()

    fun surface(request: LiveSurfaceNavigation) {
        when (request.destination) {
            KikuDestination.ASK -> {
                val state = env.snapshot.value
                if (!state.aiEnabled || state.importingAudio) return
                if (state.liveSessionId != null) go(AppDestination.NOW, suggestions = true)
                else request.sessionId?.let(::meetingChat) ?: go(AppDestination.CHAT)
                request.quickAsk?.let { onQuickAsk(it.prompt) }
            }
            KikuDestination.LIVE -> go(AppDestination.NOW)
            KikuDestination.CITATIONS -> go(AppDestination.NOW, suggestions = true)
            KikuDestination.DIAGNOSTICS, KikuDestination.SOURCE_INFO -> go(AppDestination.SETTINGS)
            KikuDestination.NOTIFICATION_SETTINGS -> {
                launch(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, env.context.packageName))
                return
            }
        }
        launch(Intent(env.context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    fun meetingChat(id: String) {
        env.work("meeting-chat") {
            if (!env.snapshot.value.aiEnabled || !env.store.isActive(id)) return@work
            val selected = ChatScope.Selected(listOf(id))
            val current = env.snapshot.value.chat.current
            if (current?.scope == selected) go(AppDestination.CHAT, focus = true)
            else chat.newConversation(selected) {
                if (env.snapshot.value.aiEnabled && env.store.isActive(id)) go(AppDestination.CHAT, focus = true)
            }
        }
    }

    fun source(citation: ChatCitation, seek: Boolean) = env.work("chat-source") {
        val resolved = ChatCitationResolver(env.store, env.notes).resolve(listOf(citation)).single()
        if (resolved.status != ChatCitationStatus.AVAILABLE) {
            env.update { it.copy(chat = it.chat.copy(error = "This source was changed, hidden, or is unavailable")) }
            return@work
        }
        openActive(citation.meetingId, citation, seek)
    }

    fun sessionLink(id: String) {
        env.work("session-link") { openActive(id) }
    }

    private suspend fun openActive(id: String, citation: ChatCitation? = null, seek: Boolean = false) {
        sessions.openActive(id).join()
        val ticket = tickets.incrementAndGet()
        synchronized(env.store) {
            env.update { it.withMeetingLink(env.store, id, ticket, citation, seek) }
        }
    }

    fun external(intent: Intent?) {
        if (intent == null) env.update { it.copy(error = "This system settings screen is unavailable") }
        else launch(intent)
    }

    private fun go(destination: AppDestination, focus: Boolean = false, suggestions: Boolean = false) {
        env.update { it.copy(navigation = AppNavigation(tickets.incrementAndGet(), destination,
            focusComposer = focus, showSuggestions = suggestions)) }
    }

    private fun launch(intent: Intent) {
        try {
            env.context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: android.content.ActivityNotFoundException) {
            env.update { it.copy(error = "Open Kiku from its notification or launcher") }
        } catch (_: SecurityException) {
            env.update { it.copy(error = "Android blocked opening Kiku; use its notification or launcher") }
        }
    }
}
