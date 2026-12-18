package com.kiku.core

/**
 * How audio was captured (ADR-0003). Stated in the UI before recording and recorded in the meeting file,
 * because "why did it not hear them" is the question a reader asks after the fact.
 */
enum class CaptureTier {
    /** Microphone only. You are transcribed; they are not. */
    MIC_ONLY,

    /** Microphone + `AudioPlaybackCapture`. Stops when the screen locks (Android 15 QPR1+). */
    PLAYBACK,

    /** Microphone + telephony downlink through Shizuku. No VoIP or uplink; survives lock; needs a grant. */
    PRIVILEGED
}

/**
 * The recording state machine, taken from Meetily's pipeline and kept explicit so a crash has a name
 * (docs/research/interaction-patterns.md). [STOPPING] is separate from [RECORDING] because a stop is a
 * flush, not a truncation: the dock shows it, and nothing is final until [SAVING] finishes.
 */
enum class SessionPhase {
    IDLE,
    RECORDING,
    STOPPING,
    TRANSCRIBING,
    SAVING,
    DONE,
    FAILED
}

/**
 * Everything about a session that is not a transcript line. Written into the meeting file's frontmatter and
 * the JSONL store, so a session can be reopened without re-deriving anything.
 *
 * [endedAtMs] is null while recording; a session with no end is recovered as unfinished on next launch rather
 * than pretending it is complete.
 */
data class SessionMeta(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val captureTier: CaptureTier = CaptureTier.MIC_ONLY,
    val liveModelId: String? = null,
    val finalModelId: String? = null,
    val title: DerivedTitle? = null,
    val participants: List<String> = emptyList(),
    val phase: SessionPhase = SessionPhase.IDLE
) {
    val durationMs: Long get() = ((endedAtMs ?: startedAtMs) - startedAtMs).coerceAtLeast(0)
    val isFinished: Boolean get() = endedAtMs != null && phase == SessionPhase.DONE
}

/**
 * One action item as the meeting file writes it. Owner before due, one line each (ADR-0007), because
 * OpenOats' parser reads them in that order.
 */
data class ActionItem(
    val task: String,
    val owner: String? = null,
    val dueIsoDate: String? = null
) {
    init {
        require(task.isNotBlank()) { "an action item needs a task" }
        require(dueIsoDate == null || Regex("""\d{4}-\d{2}-\d{2}""").matches(dueIsoDate)) {
            "due date must be YYYY-MM-DD, was '$dueIsoDate'"
        }
    }
}

/** The model-written part of a meeting file: the three sections above the transcript (ADR-0007). */
data class MeetingNotes(
    val summary: String? = null,
    val actionItems: List<ActionItem> = emptyList(),
    val decisions: List<String> = emptyList()
) {
    val isEmpty: Boolean get() = summary.isNullOrBlank() && actionItems.isEmpty() && decisions.isEmpty()
}
