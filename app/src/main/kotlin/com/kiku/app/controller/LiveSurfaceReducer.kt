package com.kiku.app.controller

import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase

/**
 * The narrow input events from which the host builds [LiveSurfaceState]. The production adapter may construct
 * the state directly, but the reducer is the canonical projection: it bounds transcript lines, strips preview
 * text while the preference is off, clamps meter values, and ignores a tick from a previous session.
 */
sealed interface LiveSurfaceEvent {
    data class CaptureStarted(val sessionId: String, val captureTier: CaptureTier) : LiveSurfaceEvent

    data class CaptureTick(
        val sessionId: String,
        val phase: SessionPhase,
        val elapsedMs: Long,
        val paused: Boolean,
        val muted: Boolean,
        val micLevel: Float,
        val systemLevel: Float
    ) : LiveSurfaceEvent

    data object CaptureEnded : LiveSurfaceEvent

    data class TranscriptUpdated(val lines: List<SurfaceTranscriptLine>) : LiveSurfaceEvent
    data class SuggestionChanged(val suggestion: SurfaceSuggestion?) : LiveSurfaceEvent
    data class NoticeChanged(val notice: SurfaceNotice?) : LiveSurfaceEvent
    data class StreamSilenceChanged(val micSilent: Boolean, val systemSilent: Boolean) : LiveSurfaceEvent
    data class ModelHealthChanged(val modelHealth: SurfaceModelHealth) : LiveSurfaceEvent
    data class AccessChanged(
        val overlayAccess: SurfaceAccess,
        val notificationAvailable: Boolean
    ) : LiveSurfaceEvent

    data class PreferencesChanged(
        val floatingControlsEnabled: Boolean,
        val previewEnabled: Boolean
    ) : LiveSurfaceEvent

    data class AppVisibilityChanged(val appVisible: Boolean) : LiveSurfaceEvent
}

/** Pure state projection for the floating surface. No Android type, flow or I/O is involved. */
object LiveSurfaceReducer {
    fun reduce(state: LiveSurfaceState, event: LiveSurfaceEvent): LiveSurfaceState = when (event) {
        is LiveSurfaceEvent.CaptureStarted -> started(state, event)
        is LiveSurfaceEvent.CaptureTick -> tick(state, event)
        LiveSurfaceEvent.CaptureEnded -> cleared(state)
        is LiveSurfaceEvent.TranscriptUpdated -> transcript(state, event)
        is LiveSurfaceEvent.SuggestionChanged -> suggestion(state, event)
        is LiveSurfaceEvent.NoticeChanged -> notice(state, event)
        is LiveSurfaceEvent.StreamSilenceChanged -> silence(state, event)
        is LiveSurfaceEvent.ModelHealthChanged -> state.copy(modelHealth = event.modelHealth)
        is LiveSurfaceEvent.AccessChanged -> state.copy(
            overlayAccess = event.overlayAccess,
            notificationAvailable = event.notificationAvailable
        )
        is LiveSurfaceEvent.PreferencesChanged -> preferences(state, event)
        is LiveSurfaceEvent.AppVisibilityChanged -> state.copy(appVisible = event.appVisible)
    }

    private fun transcript(state: LiveSurfaceState, event: LiveSurfaceEvent.TranscriptUpdated) =
        if (state.sessionId == null || !state.previewEnabled) state
        else state.copy(transcriptLines = boundedTranscript(event.lines))

    private fun suggestion(state: LiveSurfaceState, event: LiveSurfaceEvent.SuggestionChanged) =
        if (state.sessionId == null || !state.aiEnabled) state else {
            state.copy(suggestion = event.suggestion?.boundedTo(state.previewEnabled))
        }

    private fun notice(state: LiveSurfaceState, event: LiveSurfaceEvent.NoticeChanged) =
        if (state.sessionId == null) state else state.copy(notice = event.notice)

    private fun silence(state: LiveSurfaceState, event: LiveSurfaceEvent.StreamSilenceChanged) =
        if (state.sessionId == null) state else state.copy(
            micSilent = event.micSilent,
            systemSilent = event.systemSilent
        )

    private fun preferences(state: LiveSurfaceState, event: LiveSurfaceEvent.PreferencesChanged) = state.copy(
        floatingControlsEnabled = event.floatingControlsEnabled,
        previewEnabled = event.previewEnabled,
        transcriptLines = if (event.previewEnabled) state.transcriptLines else emptyList(),
        suggestion = if (event.previewEnabled) state.suggestion else state.suggestion?.copy(previewLine = null)
    )

    private fun started(state: LiveSurfaceState, event: LiveSurfaceEvent.CaptureStarted): LiveSurfaceState {
        if (event.sessionId.isBlank()) return state
        return state.copy(
            sessionId = event.sessionId,
            phase = SessionPhase.RECORDING,
            elapsedMs = 0L,
            paused = false,
            muted = false,
            micLevel = 0f,
            systemLevel = 0f,
            micSilent = false,
            systemSilent = false,
            captureTier = event.captureTier,
            modelHealth = SurfaceModelHealth.NOT_CHECKED,
            suggestion = null,
            notice = null,
            transcriptLines = emptyList()
        )
    }

    private fun tick(state: LiveSurfaceState, event: LiveSurfaceEvent.CaptureTick): LiveSurfaceState {
        if (event.sessionId != state.sessionId) return state
        val elapsed = event.elapsedMs.coerceAtLeast(0L)
        if (event.phase in TERMINAL_PHASES) {
            return cleared(state).copy(phase = event.phase, elapsedMs = elapsed)
        }
        return state.copy(
            phase = event.phase,
            elapsedMs = elapsed,
            paused = event.paused,
            muted = event.muted,
            micLevel = level(event.micLevel),
            systemLevel = level(event.systemLevel)
        )
    }

    private fun cleared(state: LiveSurfaceState): LiveSurfaceState = state.copy(
        sessionId = null,
        phase = SessionPhase.IDLE,
        elapsedMs = 0L,
        paused = false,
        muted = false,
        micLevel = 0f,
        systemLevel = 0f,
        micSilent = false,
        systemSilent = false,
        modelHealth = SurfaceModelHealth.NOT_CHECKED,
        suggestion = null,
        notice = null,
        transcriptLines = emptyList()
    )

    private fun boundedTranscript(lines: List<SurfaceTranscriptLine>): List<SurfaceTranscriptLine> {
        val distinct = lines
            .asReversed()
            .filter { it.text.isNotBlank() }
            .distinctBy { it.id }
            .asReversed()
        val newestProvisional = distinct.lastOrNull { it.provisional }
        return distinct
            .filter { !it.provisional || it.id == newestProvisional?.id }
            .takeLast(LiveSurfaceState.MAX_TRANSCRIPT_LINES)
    }

    private fun SurfaceSuggestion.boundedTo(previewEnabled: Boolean): SurfaceSuggestion =
        if (previewEnabled) this else copy(previewLine = null)

    private fun level(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f

    private val TERMINAL_PHASES = setOf(SessionPhase.IDLE, SessionPhase.DONE, SessionPhase.FAILED)
}
