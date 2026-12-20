package com.kiku.app.ui

import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.gateway.Role
import com.kiku.app.ui.components.ThinkingPicker
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.kiku.app.controller.AppController
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.ui.components.QuietLoading
import com.kiku.app.ui.chat.ChatScreen
import com.kiku.core.chat.ChatCitation
import com.kiku.app.ui.components.QuietSecondaryButton
import com.kiku.app.ui.live.LiveDock
import com.kiku.app.ui.live.LiveTranscriptPane
import com.kiku.app.ui.live.SuggestionPeek
import com.kiku.app.ui.live.SuggestionSheet
import com.kiku.app.ui.notes.NotesScreen
import com.kiku.app.ui.now.NowScreen
import com.kiku.app.ui.onboarding.OnboardingScreen
import com.kiku.app.ui.session.SessionDetailScreen
import com.kiku.app.ui.session.SessionPane
import com.kiku.app.ui.sessions.SessionsScreen
import com.kiku.app.ui.settings.SettingsScreen

/**
 * The shell. While a meeting is recording the dock and the suggestion peek are shared chrome under the
 * current destination, so Sessions/Notes/Settings (and later Chat) stay reachable without stopping capture.
 * The transcript itself is the Now destination's live pane, not a second full-screen takeover.
 */
@Composable
internal fun KikuSurface(
    controller: AppController,
    snapshot: AppSnapshot,
    showOnboarding: Boolean,
    live: Boolean,
    openSessionId: String?,
    openPane: SessionPane,
    tab: KikuTab,
    onOpenSession: (String, SessionPane) -> Unit,
    onCloseSession: () -> Unit,
    onRequestLeave: () -> Unit,
    onTab: (KikuTab) -> Unit,
    chatFocusTicket: Long?,
    suggestionTicket: Long?
) {
    var suggestionOpen by remember { mutableStateOf(false) }
    LaunchedEffect(live, snapshot.aiEnabled) { if (!live || !snapshot.aiEnabled) suggestionOpen = false }
    LaunchedEffect(suggestionTicket) {
        if (suggestionTicket != null && live && snapshot.aiEnabled) suggestionOpen = true
    }
    when {
        showOnboarding -> OnboardingScreen(controller = controller, snapshot = snapshot)
        openSessionId != null -> Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).destinationInsets()) {
                SessionOrLoading(
                    controller = controller,
                    snapshot = snapshot,
                    openSessionId = openSessionId,
                    openPane = openPane,
                    onCloseSession = onCloseSession
                )
            }
            if (live) {
                LiveDock(
                    snapshot = snapshot,
                    onPauseResume = controller::pauseResume,
                    onToggleMute = controller::toggleMute,
                    onDiscard = controller::discardRecording,
                    onStop = if (snapshot.importingAudio) onRequestLeave else controller::stop
                )
            }
        }
        else -> Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).destinationInsets().destinationMotion(tab, live)) {
                TabContent(
                    controller = controller,
                    snapshot = snapshot,
                    tab = tab,
                    live = live,
                    onOpenSession = onOpenSession,
                    onTab = onTab,
                    onRequestLeave = onRequestLeave,
                    onOpenAsk = { suggestionOpen = true },
                    chatFocusTicket = chatFocusTicket
                )
            }
            if (live) {
                if (snapshot.aiEnabled && snapshot.suggestions.isNotEmpty()) {
                    SuggestionPeek(snapshot.suggestions.first(), onOpen = { suggestionOpen = true })
                }
                LiveDock(
                    snapshot = snapshot,
                    onPauseResume = controller::pauseResume,
                    onToggleMute = controller::toggleMute,
                    onDiscard = controller::discardRecording,
                    onStop = if (snapshot.importingAudio) onRequestLeave else controller::stop
                )
            }
            KikuTabBar(selected = tab, onSelect = onTab, aiEnabled = snapshot.aiEnabled)
        }
    }
    if (live && suggestionOpen && snapshot.aiEnabled) {
        var effort by remember(snapshot.liveSessionId) { mutableStateOf<ThinkingLevel?>(null) }
        SuggestionSheet(
            onRead = controller::markSuggestionsRead,
            suggestions = snapshot.suggestions,
            queryMessage = snapshot.queryMessage,
            onFeedback = controller::feedback,
            onAsk = { controller.askWithThinking(it, effort); effort = null },
            promptOptions = { ThinkingPicker(snapshot, Role.SUGGESTIONS, effort) { effort = it } },
            onDismiss = { suggestionOpen = false }
        )
    }
}

// The weighted pane already ends above the tabs, dock and peek. Count that measured space toward
// child IME padding, even when the height of the chrome changes during a recording.
private fun Modifier.destinationInsets(): Modifier = fillMaxWidth().recalculateWindowInsets()

@Composable
private fun SessionOrLoading(
    controller: AppController,
    snapshot: AppSnapshot,
    openSessionId: String,
    openPane: SessionPane,
    onCloseSession: () -> Unit
) {
    val document = snapshot.document?.takeIf { it.id == openSessionId }
    if (document == null) {
        Column(Modifier.fillMaxSize()) {
            QuietLoading("Opening the session…")
            QuietSecondaryButton("Back", onClick = onCloseSession)
        }
    } else {
        SessionDetailScreen(
            controller = controller,
            snapshot = snapshot,
            document = document,
            initialPane = openPane,
            onBack = onCloseSession
        )
    }
}

@Composable
private fun TabContent(
    controller: AppController,
    snapshot: AppSnapshot,
    tab: KikuTab,
    live: Boolean,
    onOpenSession: (String, SessionPane) -> Unit,
    onTab: (KikuTab) -> Unit,
    onRequestLeave: () -> Unit,
    onOpenAsk: () -> Unit,
    chatFocusTicket: Long?
) {
    var chatLevel by remember(tab, snapshot.chat.current?.id) { mutableStateOf<ThinkingLevel?>(null) }
    when (tab) {
        KikuTab.NOW -> if (live) {
            LiveTranscriptPane(
                controller = controller,
                snapshot = snapshot,
                onRequestLeave = onRequestLeave,
                onOpenAsk = onOpenAsk
            )
        } else {
            NowScreen(controller, snapshot) { onOpenSession(it, SessionPane.TRANSCRIPT) }
        }
        KikuTab.SESSIONS -> SessionsScreen(
            controller = controller,
            snapshot = snapshot,
            onOpenSession = { onOpenSession(it, SessionPane.TRANSCRIPT) }
        )
        KikuTab.CHAT -> ChatScreen(
            state = snapshot.chat,
            onScopeChange = controller::setChatScope,
            onNewConversation = controller::newChat,
            onFind = controller::findInLibrary,
            onOpenConversation = controller::openChat,
            onArchiveConversation = controller::archiveChat,
            onUnarchiveConversation = controller::unarchiveChat,
            onRenameConversation = controller::renameChat,
            onSetChatTags = controller::setChatTags,
            onDraftChange = controller::saveChatDraft,
            onSend = { controller.sendWithThinking(it, chatLevel); chatLevel = null },
            promptOptions = { ThinkingPicker(snapshot, Role.CHAT, chatLevel) { chatLevel = it } },
            onCancel = controller::cancelChat,
            onRetry = controller::retryChat,
            onDeleteConversation = controller::deleteChat,
            onCitation = { controller.openChatCitation(it, false) },
            onSeek = { id, at ->
                snapshot.chat.current?.messages?.flatMap { it.citations }
                    ?.filterIsInstance<ChatCitation.Transcript>()
                    ?.firstOrNull { it.meetingId == id && it.timestampMs == at }
                    ?.let { controller.openChatCitation(it, true) }
            },
            onDismissError = controller::clearChatError,
            onSettings = { onTab(KikuTab.SETTINGS) },
            focusTicket = chatFocusTicket
        )
        KikuTab.NOTES -> NotesScreen(
            controller = controller,
            snapshot = snapshot,
            onOpenNotes = { onOpenSession(it, SessionPane.NOTES) },
            onOpenSettings = { onTab(KikuTab.SETTINGS) }
        )
        KikuTab.SETTINGS -> SettingsScreen(controller, snapshot)
    }
}
