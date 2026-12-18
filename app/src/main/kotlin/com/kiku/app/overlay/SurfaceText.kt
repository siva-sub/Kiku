package com.kiku.app.overlay

import com.kiku.app.controller.LiveSurfaceState
import com.kiku.app.controller.SurfaceModelHealth
import com.kiku.core.CaptureTier
import com.kiku.core.SessionPhase
import java.util.Locale

/** Presentation strings only; every value is derived from the injected surface state. */
object SurfaceText {
    fun elapsed(ms: Long): String {
        val seconds = (ms / 1_000L).coerceAtLeast(0L)
        val hours = seconds / 3_600L
        val minutes = (seconds / 60L) % 60L
        val remainder = seconds % 60L
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, remainder)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, remainder)
        }
    }

    /** Short enough for the 56 dp bubble even at a large system font scale. */
    fun bubbleElapsed(ms: Long): String {
        val seconds = (ms / 1_000L).coerceAtLeast(0L)
        return when {
            seconds >= 3_600L -> "${seconds / 3_600L}h"
            seconds >= 60L -> "${seconds / 60L}m"
            else -> "${seconds}s"
        }
    }

    fun stateWords(state: LiveSurfaceState): String = when {
        state.phase == SessionPhase.STOPPING -> "Stopping"
        state.phase == SessionPhase.TRANSCRIBING -> "Transcribing"
        state.phase == SessionPhase.SAVING -> "Saving"
        state.phase == SessionPhase.FAILED -> "Failed"
        !state.isCaptureActive -> "Not recording"
        state.paused -> "Paused"
        state.muted -> "Mic muted"
        else -> "Recording"
    }

    fun sourceLabel(tier: CaptureTier): String = when (tier) {
        CaptureTier.MIC_ONLY -> "Microphone"
        CaptureTier.PLAYBACK -> "Mic + app audio"
        CaptureTier.PRIVILEGED -> "Mic + call audio"
    }

    fun modelHealthLabel(health: SurfaceModelHealth): String = when (health) {
        SurfaceModelHealth.NOT_CHECKED -> "Models: not checked"
        SurfaceModelHealth.CHECKING -> "Models: checking"
        SurfaceModelHealth.READY -> "Models: ready"
        SurfaceModelHealth.LOADING -> "Models: loading"
        SurfaceModelHealth.MISSING -> "Models: missing"
        SurfaceModelHealth.FAILED -> "Models: failed"
    }

    fun promptBadge(unreadCount: Int): String = when (unreadCount) {
        0 -> "Prompt"
        1 -> "1 new prompt"
        else -> "$unreadCount new prompts"
    }

    fun evidenceLabel(count: Int): String = when (count) {
        0 -> "No sources"
        1 -> "1 source"
        else -> "$count sources"
    }

    fun transcriptState(provisional: Boolean): String = if (provisional) "Provisional" else "Final"
}
