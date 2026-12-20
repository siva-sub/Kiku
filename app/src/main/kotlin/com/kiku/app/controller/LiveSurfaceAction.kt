package com.kiku.app.controller

/**
 * Every command the floating surface may request. Session-bound actions carry the session they were drawn
 * for; the controller must ignore the action when that id no longer matches, so a tap on a stale Stop never
 * ends a meeting the reader started afterwards.
 *
 * Opening Ask or citations is a request to bring foreground Kiku forward. The overlay never hosts an input
 * field, never asks a provider directly, and never starts capture.
 */
/** Fixed one-tap questions; the overlay never carries free text. */
enum class QuickAsk(val prompt: String) {
    DECISIONS("What has been decided so far in this meeting? Cite the relevant turns."),
    SUMMARY("Summarize the last few minutes of this meeting in three bullets. Cite the relevant turns."),
    RISKS("What risks or open questions have come up in this meeting? Cite the relevant turns."),
    PUSHBACK("Draft a respectful pushback to the last questionable claim, citing the transcript.")
}

sealed interface LiveSurfaceAction {
    val expectedSessionId: String?

    data class TogglePause(override val expectedSessionId: String) : LiveSurfaceAction
    data class ToggleMute(override val expectedSessionId: String) : LiveSurfaceAction
    data class Stop(override val expectedSessionId: String) : LiveSurfaceAction
    data class Discard(override val expectedSessionId: String) : LiveSurfaceAction

    /** Neither viewing nor dismissing a prompt requests generation or sends content to a provider. */
    sealed interface Prompt : LiveSurfaceAction {
        override val expectedSessionId: String
        val suggestionId: String
    }

    data class ReadPrompt(override val expectedSessionId: String, override val suggestionId: String) : Prompt
    data class DismissPrompt(override val expectedSessionId: String, override val suggestionId: String) : Prompt

    data class OpenAsk(
        override val expectedSessionId: String,
        val suggestionId: String? = null
    ) : LiveSurfaceAction

    data class AskQuick(
        override val expectedSessionId: String,
        val quick: QuickAsk
    ) : LiveSurfaceAction

    data class OpenCitations(
        override val expectedSessionId: String,
        val suggestionId: String? = null
    ) : LiveSurfaceAction

    data object OpenKiku : LiveSurfaceAction {
        override val expectedSessionId: String? = null
    }

    data object OpenDiagnostics : LiveSurfaceAction {
        override val expectedSessionId: String? = null
    }

    data object OpenSourceInfo : LiveSurfaceAction {
        override val expectedSessionId: String? = null
    }

    data object OpenNotificationSettings : LiveSurfaceAction {
        override val expectedSessionId: String? = null
    }

    /**
     * A command is current only for the session it names. Pause, mute and stop additionally require capture
     * to still be active; foreground-opening commands are harmless once the same session has stopped.
     */
    fun accepts(state: LiveSurfaceState): Boolean {
        val expected = expectedSessionId ?: return true
        if (state.sessionId != expected) return false
        return when (this) {
            is TogglePause, is ToggleMute, is Stop, is Discard -> state.isCaptureActive
            is Prompt -> state.isCaptureActive && state.aiEnabled && state.suggestion?.id == suggestionId &&
                (this !is ReadPrompt || state.previewEnabled && state.suggestion.previewLine != null)
            is OpenAsk, is OpenCitations, is AskQuick -> state.aiEnabled
            else -> true
        }
    }
}
