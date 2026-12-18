package com.kiku.app.controller

import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind

/**
 * The overlay's complete view of the model boundary. It exists so the floating window never receives an
 * `AppSnapshot` (documents, providers, the whole transcript) and never learns a secret it cannot display.
 *
 * Every field is injected by the host. [NOT_CHECKED] is the default for both access and model health: a
 * surface that has not been told otherwise must not claim a permission is granted or a model is ready.
 */
data class LiveSurfaceState(
    val sessionId: String? = null,
    val phase: SessionPhase = SessionPhase.IDLE,
    val elapsedMs: Long = 0L,
    val paused: Boolean = false,
    val muted: Boolean = false,
    val micLevel: Float = 0f,
    val systemLevel: Float = 0f,
    val micSilent: Boolean = false,
    val systemSilent: Boolean = false,
    val captureTier: CaptureTier = CaptureTier.MIC_ONLY,
    val modelHealth: SurfaceModelHealth = SurfaceModelHealth.NOT_CHECKED,
    val suggestion: SurfaceSuggestion? = null,
    val notice: SurfaceNotice? = null,
    val transcriptLines: List<SurfaceTranscriptLine> = emptyList(),
    /** Explicit user preference. The floating surface stays absent until this is true. */
    val floatingControlsEnabled: Boolean = false,
    /** Optional transcript and one-line suggestion text. Off by default. */
    val previewEnabled: Boolean = false,
    val overlayAccess: SurfaceAccess = SurfaceAccess.NOT_CHECKED,
    val notificationAvailable: Boolean = false,
    /** True only while a Kiku activity is visible; injected, never inferred from the overlay window. */
    val appVisible: Boolean = false,
    /** Independent of speech recognition and the explicit text-preview preference. */
    val aiEnabled: Boolean = true
) {
    init {
        require(sessionId == null || sessionId.isNotBlank()) { "a surface session id cannot be blank" }
        require(elapsedMs >= 0L) { "elapsed time cannot be negative" }
        require(micLevel.isFinite() && micLevel in 0f..1f) { "mic level must be a finite 0..1 value" }
        require(systemLevel.isFinite() && systemLevel in 0f..1f) { "system level must be a finite 0..1 value" }
        require(transcriptLines.size <= MAX_TRANSCRIPT_LINES) {
            "the overlay may receive at most $MAX_TRANSCRIPT_LINES transcript lines"
        }
        require(transcriptLines.distinctBy { it.id }.size == transcriptLines.size) {
            "surface transcript lines must be distinct"
        }
        require(transcriptLines.count { it.provisional } <= 1) {
            "the overlay may show at most one provisional line"
        }
        require(previewEnabled || suggestion?.previewLine == null) {
            "suggestion text must not be projected while the preview preference is off"
        }
    }

    /** Active capture is the only state in which the floating controls may be visible. */
    val isCaptureActive: Boolean
        get() = sessionId != null && phase == SessionPhase.RECORDING

    /** The fallback the host should use when there is no visible overlay window. */
    fun fallback(overlayWindowVisible: Boolean): LiveSurfaceFallbackDecision =
        decideLiveSurfaceFallback(this, overlayWindowVisible)

    /** A session-bound action is safe to send only while it still names this state's session. */
    fun accepts(action: LiveSurfaceAction): Boolean = action.accepts(this)

    companion object {
        const val MAX_TRANSCRIPT_LINES = 3
    }
}

/** Model readiness is an injected fact, never a guess: [NOT_CHECKED] is not [READY]. */
enum class SurfaceModelHealth { NOT_CHECKED, CHECKING, READY, LOADING, MISSING, FAILED }

/** Special-access status supplied by the host. The overlay itself still re-checks `Settings.canDrawOverlays`. */
enum class SurfaceAccess { NOT_CHECKED, GRANTED, DENIED }

enum class SurfaceNoticeKind { INFO, WARN, ERROR }

/**
 * A bounded suggestion projection. [previewLine] is null unless the reader enabled the one-line preview, so
 * turning the preference off removes the text from the window's state rather than merely hiding it in the UI.
 */
data class SurfaceSuggestion(
    val id: String,
    val kind: SuggestionKind,
    val evidenceCount: Int,
    val previewLine: String? = null,
    val isAskResult: Boolean = false,
    val trigger: TriggerKind? = null,
    val unreadCount: Int = 1,
    val latestSeen: Boolean = false
) {
    init {
        require(id.isNotBlank()) { "a suggestion needs an id" }
        require(evidenceCount >= 0) { "evidence count cannot be negative" }
        require(unreadCount >= 0) { "unread count cannot be negative" }
        require(previewLine == null || previewLine.isNotBlank()) { "a preview line cannot be blank" }
    }
}

/** One of at most three transcript lines in the expanded surface. Provisional lines are visually distinct. */
data class SurfaceTranscriptLine(
    val id: String,
    val speaker: String,
    val text: String,
    val provisional: Boolean
) {
    init {
        require(id.isNotBlank()) { "a transcript line needs an id" }
        require(speaker.isNotBlank()) { "a transcript line needs a speaker label" }
        require(text.isNotBlank()) { "a transcript line needs text" }
    }
}

/** A captured-status notice with at most one foreground-Kiku action. */
data class SurfaceNotice(
    val kind: SurfaceNoticeKind,
    val text: String,
    val actionLabel: String? = null,
    val action: LiveSurfaceAction? = null
) {
    init {
        require(text.isNotBlank()) { "a notice needs text" }
        require((actionLabel == null) == (action == null)) {
            "a notice action and its label must be supplied together"
        }
    }
}
