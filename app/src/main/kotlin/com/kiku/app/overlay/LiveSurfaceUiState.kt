package com.kiku.app.overlay

import com.kiku.app.controller.LiveSurfaceAction
import com.kiku.app.controller.LiveSurfaceState

/** Previewing is a local, explicit opt-in. Otherwise the full card is opened in foreground Kiku. */
internal fun LiveSurfaceState.promptAction(): LiveSurfaceAction? {
    val id = sessionId ?: return null
    val card = suggestion ?: return null
    if (!aiEnabled || !isCaptureActive) return null
    // After reading the newest excerpt, the remaining unread cards are in the foreground stack.
    val olderUnread = card.latestSeen && card.unreadCount > 0
    return if (previewEnabled && card.previewLine != null && !olderUnread) {
        LiveSurfaceAction.ReadPrompt(id, card.id)
    } else {
        LiveSurfaceAction.OpenCitations(id, card.id)
    }
}

/** The reader's local choice; it never round-trips through the controller and never auto-advances. */
enum class SurfacePanel { BUBBLE, CONTROLS, EXPANDED }

data class LiveSurfaceUiState(
    val sessionId: String? = null,
    val panel: SurfacePanel = SurfacePanel.BUBBLE
) {
    companion object {
        fun forSession(
            sessionId: String?,
            panel: SurfacePanel = SurfacePanel.BUBBLE
        ): LiveSurfaceUiState = LiveSurfaceUiState(sessionId = sessionId, panel = panel)
    }
}

sealed interface LiveSurfaceUiEvent {
    data object TapBubble : LiveSurfaceUiEvent
    data object ShowControls : LiveSurfaceUiEvent
    data object Expand : LiveSurfaceUiEvent
    data object Collapse : LiveSurfaceUiEvent
    data class SessionChanged(val sessionId: String?) : LiveSurfaceUiEvent
}

/** The reader explicitly opens controls or options. A new session always starts collapsed. */
object LiveSurfaceUiReducer {
    fun reduce(state: LiveSurfaceUiState, event: LiveSurfaceUiEvent): LiveSurfaceUiState = when (event) {
        LiveSurfaceUiEvent.TapBubble -> if (state.panel == SurfacePanel.BUBBLE) {
            state.copy(panel = SurfacePanel.CONTROLS)
        } else {
            state
        }
        LiveSurfaceUiEvent.ShowControls -> state.copy(panel = SurfacePanel.CONTROLS)
        LiveSurfaceUiEvent.Expand -> state.copy(panel = SurfacePanel.EXPANDED)
        LiveSurfaceUiEvent.Collapse -> state.copy(panel = SurfacePanel.BUBBLE)
        is LiveSurfaceUiEvent.SessionChanged -> if (event.sessionId == state.sessionId) {
            state
        } else {
            LiveSurfaceUiState(sessionId = event.sessionId, panel = SurfacePanel.BUBBLE)
        }
    }
}
