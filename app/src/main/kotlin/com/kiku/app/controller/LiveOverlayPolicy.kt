package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.capture.CaptureState
import com.kiku.core.SessionPhase
import com.kiku.core.Suggestion
import com.kiku.core.Utterance

/** The two persisted floating-control choices. Both default to off; a suggestion never implies the preview. */
internal data class LiveOverlayPreferences(
    val floatingControlsEnabled: Boolean = false,
    val previewEnabled: Boolean = false
)

/** Which typed Kiku destination the parent should bring to the foreground. The overlay never hosts a text field. */
enum class KikuDestination { LIVE, ASK, CITATIONS, DIAGNOSTICS, SOURCE_INFO, NOTIFICATION_SETTINGS }

data class LiveSurfaceNavigation(
    val destination: KikuDestination,
    val sessionId: String? = null,
    val suggestionId: String? = null,
    val quickAsk: QuickAsk? = null
)

/**
 * The narrow projection from the app snapshot to the overlay state. It takes the snapshot's live fields, never
 * the session document; provider configuration, model secrets and note text are not reachable from here.
 */
internal object LiveOverlayProjection {
    private const val MAX_PREVIEW_CHARS = 320

    fun project(
        snapshot: AppSnapshot,
        capture: CaptureState,
        preferences: LiveOverlayPreferences,
        appVisible: Boolean,
        overlayAccess: SurfaceAccess,
        notificationAvailable: Boolean,
        modelHealth: SurfaceModelHealth = SurfaceModelHealth.NOT_CHECKED,
        notice: SurfaceNotice? = null,
        unreadCount: Int = snapshot.suggestions.size,
        latestSeen: Boolean = false
    ): LiveSurfaceState {
        // Import may share the recording phase during decoding. It is never an active microphone.
        val sessionId = snapshot.liveSessionId?.takeIf { it.isNotBlank() && !snapshot.importingAudio }
        val sameCapture = sessionId != null && capture.sessionId == sessionId
        return LiveSurfaceState(
            sessionId = sessionId,
            phase = if (snapshot.importingAudio) SessionPhase.IDLE else snapshot.phase,
            elapsedMs = snapshot.elapsedMs,
            paused = snapshot.paused,
            muted = snapshot.muted,
            micLevel = level(snapshot.micLevel),
            systemLevel = level(snapshot.remoteLevel),
            micSilent = sameCapture && capture.micSilent,
            systemSilent = sameCapture && capture.remoteSilent,
            captureTier = snapshot.captureTier,
            modelHealth = modelHealth,
            aiEnabled = snapshot.aiEnabled,
            suggestion = if (sessionId != null && snapshot.aiEnabled) {
                snapshot.suggestions.firstOrNull()?.boundedTo(preferences.previewEnabled, unreadCount, latestSeen)
            } else null,
            notice = notice.takeIf { sessionId != null } ?: snapshot.promptApproval(sessionId),
            transcriptLines = if (sessionId != null && preferences.previewEnabled) {
                transcriptLines(snapshot)
            } else emptyList(),
            floatingControlsEnabled = preferences.floatingControlsEnabled,
            previewEnabled = preferences.previewEnabled,
            overlayAccess = overlayAccess,
            notificationAvailable = notificationAvailable,
            appVisible = appVisible
        )
    }

    private fun Suggestion.boundedTo(previewEnabled: Boolean, unreadCount: Int, latestSeen: Boolean) =
        SurfaceSuggestion(
            id = id,
            kind = kind,
            evidenceCount = evidence.size,
            previewLine = if (previewEnabled) preview(text) else null,
            isAskResult = isAskResult,
            trigger = decision.trigger,
            unreadCount = unreadCount,
            latestSeen = latestSeen
        )

    private fun preview(text: String): String? {
        val line = text.lineSequence().firstOrNull(String::isNotBlank)?.trim() ?: return null
        if (line.length <= MAX_PREVIEW_CHARS) return line
        return line.take(MAX_PREVIEW_CHARS - 1).dropLastWhile { it.isHighSurrogate() } + "…"
    }

    private fun transcriptLines(snapshot: AppSnapshot): List<SurfaceTranscriptLine> {
        val finished = snapshot.transcript
            .filter { it.sessionId == snapshot.liveSessionId && it.droppedReason == null }
            .filter { !it.hiddenByUser && it.displayText.isNotBlank() }
            .distinctBy { it.id }
            .takeLast(LiveSurfaceState.MAX_TRANSCRIPT_LINES)
            .map { it.toSurfaceLine(provisional = false) }
        val provisionalId = "provisional:${snapshot.liveSessionId ?: "session"}"
        val pending = snapshot.pendingSpeech.lastOrNull { it.text.isNotBlank() }
        val active = snapshot.speechDrafts.values.sortedBy { it.id == snapshot.provisionalId }
            .map { it.text }.ifEmpty { listOfNotNull(snapshot.provisional.takeIf(String::isNotBlank)) }
        val preview = buildList {
            pending?.let { add(it.text) }
            addAll(active)
        }
        if (preview.isEmpty()) return finished
        val speaker = when {
            active.isEmpty() -> checkNotNull(pending).stage.caption
            preview.size > 1 -> "Drafts · ${preview.size}"
            else -> "Draft"
        }
        val budget = 114 / preview.size
        val captions = preview.joinToString("\n") { value ->
            val line = value.replace('\n', ' ')
            if (line.length <= budget) line else "…" + line.takeLast(budget - 1).dropWhile { it.isLowSurrogate() }
        }
        val draft = SurfaceTranscriptLine(provisionalId, speaker, captions, provisional = true)
        return (finished + draft).takeLast(LiveSurfaceState.MAX_TRANSCRIPT_LINES)
    }

    private fun Utterance.toSurfaceLine(provisional: Boolean) = SurfaceTranscriptLine(
        id = id,
        speaker = if (speaker == com.kiku.core.SpeakerLabel.Overlap) "Mixed audio" else speaker.display,
        text = displayText,
        provisional = provisional
    )

    private fun level(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}

/** Attach the real overlay only for an explicitly enabled, active, backgrounded session with real access. */
internal enum class FloatingHostAction { ATTACH, DETACH }

internal fun floatingHostAction(
    state: LiveSurfaceState,
    appVisible: Boolean,
    canDrawOverlays: Boolean,
    keyguardLocked: Boolean
): FloatingHostAction {
    if (!state.floatingControlsEnabled || !state.isCaptureActive) return FloatingHostAction.DETACH
    if (appVisible || !canDrawOverlays || keyguardLocked) return FloatingHostAction.DETACH
    if (state.overlayAccess != SurfaceAccess.GRANTED) return FloatingHostAction.DETACH
    return FloatingHostAction.ATTACH
}

/** What the fallback observer does when neither the window nor a notification can carry the controls. */
internal data class ControlsFallback(
    val pauseCapture: Boolean,
    val notice: SurfaceNotice?
)

/**
 * A constant, content-free sentence. It names no transcript text, session title or app package; the action opens
 * focusable Kiku, which owns the actual resume.
 */
internal fun AppSnapshot.promptApproval(id: String?): SurfaceNotice? {
    if (id == null || id != liveSessionId) return null
    if (!aiEnabled || importingAudio) return null
    if (pendingEgressRole != com.kiku.pipeline.gateway.Role.SUGGESTIONS) return null
    return SurfaceNotice(kind = SurfaceNoticeKind.INFO, text = "Open Kiku to approve live prompts",
        actionLabel = "Open Kiku", action = LiveSurfaceAction.OpenKiku)
}

internal val controlsUnavailableNotice = SurfaceNotice(
    kind = SurfaceNoticeKind.WARN,
    text = "Controls are unavailable while Kiku is in the background. The meeting was paused; open Kiku to " +
        "continue.",
    actionLabel = "Open Kiku",
    action = LiveSurfaceAction.OpenKiku
)

/**
 * Pausing is the existing bridge pause path, and only when the pure fallback says the session is unsafe. A
 * visible notification is enough control, so a normal background transition with notifications enabled never
 * pauses the microphone. An overlay-hiding host app cannot be detected; this policy does not pretend otherwise.
 */
internal fun controlsFallback(state: LiveSurfaceState, overlayWindowVisible: Boolean): ControlsFallback {
    val decision = decideLiveSurfaceFallback(state, overlayWindowVisible)
    if (!state.isCaptureActive || state.paused || !decision.shouldPause) {
        return ControlsFallback(pauseCapture = false, notice = null)
    }
    return ControlsFallback(pauseCapture = true, notice = controlsUnavailableNotice)
}

/** Coalesce repeated meter updates only until the pause is acknowledged or controls become available. */
internal class ControlsPauseGate {
    private var pendingFor: String? = null

    fun next(
        state: LiveSurfaceState, overlayWindowVisible: Boolean, snapshot: AppSnapshot, capture: CaptureState
    ): ControlsFallback {
        val fallback = controlsFallback(state, overlayWindowVisible)
        // The bridge toggles pause. The recorder can already be paused before the UI receives that update.
        val target = state.sessionId?.takeIf { fallback.pauseCapture }
            ?.takeIf { !snapshot.paused && bridgeAccepts(LiveSurfaceAction.TogglePause(it), snapshot) }
            ?.takeIf { capture.sessionId == it && capture.phase == CapturePhase.RECORDING && !capture.paused }
        val request = target != null && target != pendingFor
        pendingFor = target
        return if (request) fallback else ControlsFallback(pauseCapture = false, notice = null)
    }
}

/** Maps the overlay's typed command to the parent's navigation request; no command carries free text. */
internal fun navigationFor(
    action: LiveSurfaceAction,
    currentSessionId: String?
): LiveSurfaceNavigation? = when (action) {
    is LiveSurfaceAction.OpenAsk -> LiveSurfaceNavigation(
        KikuDestination.ASK,
        action.expectedSessionId,
        action.suggestionId
    )
    is LiveSurfaceAction.AskQuick -> LiveSurfaceNavigation(
        KikuDestination.ASK,
        action.expectedSessionId,
        quickAsk = action.quick
    )
    is LiveSurfaceAction.OpenCitations -> LiveSurfaceNavigation(
        KikuDestination.CITATIONS,
        action.expectedSessionId,
        action.suggestionId
    )
    LiveSurfaceAction.OpenKiku -> LiveSurfaceNavigation(KikuDestination.LIVE, currentSessionId)
    LiveSurfaceAction.OpenDiagnostics -> LiveSurfaceNavigation(KikuDestination.DIAGNOSTICS)
    LiveSurfaceAction.OpenSourceInfo -> LiveSurfaceNavigation(KikuDestination.SOURCE_INFO)
    LiveSurfaceAction.OpenNotificationSettings -> LiveSurfaceNavigation(KikuDestination.NOTIFICATION_SETTINGS)
    is LiveSurfaceAction.TogglePause, is LiveSurfaceAction.ToggleMute, is LiveSurfaceAction.Stop,
    is LiveSurfaceAction.Discard, is LiveSurfaceAction.Prompt -> null
}

/**
 * Re-checks a session-bound command against the bridge's current snapshot, not only the projected state. The
 * session can end between the overlay's draw and the tap.
 */
internal fun bridgeAccepts(action: LiveSurfaceAction, snapshot: AppSnapshot): Boolean {
    if (snapshot.importingAudio) return false
    if (action is LiveSurfaceAction.Prompt) {
        return snapshot.aiEnabled && snapshot.phase == SessionPhase.RECORDING &&
            snapshot.liveSessionId == action.expectedSessionId &&
            snapshot.suggestions.firstOrNull()?.id == action.suggestionId
    }
    if (action is LiveSurfaceAction.OpenCitations && action.suggestionId != null &&
        action.suggestionId != snapshot.suggestions.firstOrNull()?.id
    ) return false
    return action.accepts(
        LiveSurfaceState(
            sessionId = snapshot.liveSessionId?.takeIf(String::isNotBlank),
            phase = snapshot.phase,
            aiEnabled = snapshot.aiEnabled
        )
    )
}

/** Main-thread overlay receipt state. Keep only IDs still in this meeting’s three-card stack. */
internal class LiveOverlayReads {
    private var sessionId: String? = null
    private val seen = mutableSetOf<String>()

    fun unreadCount(snapshot: AppSnapshot): Int {
        val active = snapshot.liveSessionId?.takeIf { snapshot.aiEnabled && !snapshot.importingAudio }
        if (sessionId != active) {
            seen.clear()
            sessionId = active
        }
        if (active == null) return 0
        seen.removeAll { id -> snapshot.suggestions.none { it.id == id } }
        return snapshot.suggestions.count { it.id !in seen }
    }

    fun latestSeen(snapshot: AppSnapshot): Boolean =
        sessionId == snapshot.liveSessionId && snapshot.suggestions.firstOrNull()?.id in seen

    /** The inline preview shows only the newest card. The foreground sheet includes earlier cards. */
    fun open(snapshot: AppSnapshot, latestId: String, all: Boolean): Boolean {
        if (snapshot.suggestions.firstOrNull()?.id != latestId || unreadCount(snapshot) == 0) return false
        if (!all) return seen.add(latestId)
        snapshot.suggestions.mapTo(seen) { it.id }
        return true
    }
}
