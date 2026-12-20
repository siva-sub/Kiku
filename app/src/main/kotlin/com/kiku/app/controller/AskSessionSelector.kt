package com.kiku.app.controller

/**
 * Which meeting a reader's question is about (ADR-0023).
 *
 * The visible meeting wins while it is open; otherwise the active live session is the only honest target.
 * [isLive] is true only when the visible document *is* the recording, so a question about an older meeting can
 * never borrow the live worker's context, thresholds or audit.
 */
internal data class AskTarget(val sessionId: String, val isLive: Boolean)

internal object AskSessionSelector {
    /** The floating prompt and live composer are always about capture, even with an old document still loaded. */
    fun fromLiveSurface(state: AppSnapshot): AskTarget? =
        when {
            state.phase != com.kiku.core.SessionPhase.RECORDING -> null
            state.importingAudio || !state.aiEnabled || state.speechQueued -> null
            else -> select(null, state.liveSessionId)
        }

    fun select(documentId: String?, liveSessionId: String?): AskTarget? = when {
        documentId != null -> AskTarget(documentId, documentId == liveSessionId)
        liveSessionId != null -> AskTarget(liveSessionId, true)
        else -> null
    }
}
