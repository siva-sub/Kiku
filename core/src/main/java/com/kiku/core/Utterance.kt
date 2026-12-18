package com.kiku.core

/**
 * Which audio source an utterance came from (ADR-0002). A stream is not a speaker: the microphone is
 * always one person, the remote stream may hold several.
 */
enum class Stream { ME, THEM }

/**
 * The name shown against an utterance. [YOU] and [THEM] always exist; [remote] labels come from
 * diarization and are mapped by arrival order, never by the current cluster count — the bug OpenOats
 * documents in `DiarizationManager.speaker(forDiarizerIndex:)`, where a count-dependent rule split one
 * participant across two labels (ADR-0006).
 */
sealed interface SpeakerLabel {
    data object You : SpeakerLabel
    /** An enrolled owner exists, but this microphone span falls in the uncertainty band (ADR-0026). */
    data object UncertainYou : SpeakerLabel
    /** A microphone voice confidently does not match the owner; a stream is not an identity. */
    data object MicrophoneOther : SpeakerLabel
    data object Them : SpeakerLabel

    /**
     * The remote stream is speaking, but nothing in the evidence says which remote speaker (ADR-0031). This is
     * the honest answer where the old pipeline printed [Them] for both "the first remote voice" and "no
     * evidence at all"; it is never used for a named or confidently clustered turn.
     */
    data object Unknown : SpeakerLabel
    /** More than one active voice was detected here; this is not a participant or a word assignment. */
    data object Overlap : SpeakerLabel

    data class Remote(val n: Int) : SpeakerLabel

    /** A diarized microphone cluster that is not the enrolled owner (an in-room participant). */
    data class Local(val n: Int) : SpeakerLabel

    /**
     * A named participant, produced by speaker identification (ADR-0021). The label keeps both the person
     * and the display name so a renamed profile does not rewrite history: past meetings keep the name that
     * was shown at the time, while the session file's `x_kiku_speaker_id` still points at the living profile.
     */
    data class Named(val person: SpeakerId, val name: String) : SpeakerLabel

    /**
     * A plausible match that has not earned a name yet: the voice is close enough to be worth asking about,
     * but the evidence is short or the runner-up is close (ADR-0021/0031). The transcript shows "maybe Ana"
     * rather than silently writing Ana or dropping the hint; confirming it writes a named speaker-map event.
     */
    data class Maybe(val person: SpeakerId, val name: String) : SpeakerLabel

    /**
     * A turn assigned to a participant of THIS meeting. Identity is [MeetingParticipant.id]; the display name
     * is read from the current participant record, so a rename changes only this meeting's assigned turns.
     */
    data class LocalParticipant(val participant: MeetingParticipant) : SpeakerLabel

    /** The reader removed the participant or unassigned these turns: the speech stays, the identity does not. */
    data object Unassigned : SpeakerLabel

    val display: String
        get() = when (this) {
            You -> "You"
            UncertainYou -> "You?"
            MicrophoneOther -> "Speaker (mic)"
            Them -> "Them"
            Unknown -> "Speaker unknown"
            Overlap -> "Overlapping speech"
            is Remote -> "Speaker $n"
            is Local -> "In-room $n"
            is Named -> name
            is Maybe -> "maybe $name"
            is LocalParticipant -> participant.displayName
            Unassigned -> "Unknown"
        }

    /** Stable key for persistence. A named speaker is keyed by [Named.person], never by their display name. */
    val storageKey: String
        get() = when (this) {
            You -> "you"
            UncertainYou -> "you_uncertain"
            MicrophoneOther -> "microphone_other"
            Them -> "them"
            Unknown -> "unknown_speaker"
            Overlap -> "overlapping_speech"
            is Remote -> "remote_$n"
            is Local -> "local_$n"
            is Named -> "person:${person.value}"
            is Maybe -> "maybe:${person.value}"
            // The colon cannot occur in a Named key, so a local identity key never collides with it.
            is LocalParticipant -> "participant:${participant.id}"
            Unassigned -> "unassigned:"
        }

    /** The pre-identity name-derived key, used only to replay old JSONL without collapsing same-named people. */
    val legacyStorageKey: String
        get() = when (this) {
            is Named -> name.replace(Regex("[*:\\[\\]]"), "").trim().ifBlank { "speaker" }
            else -> storageKey
        }

    companion object {
        /** Cluster 0 stays THEM so a single remote voice reads "Them" rather than "Speaker 1". */
        fun forCluster(index: Int): SpeakerLabel = if (index <= 0) Them else Remote(index + 1)
    }
}

/** Whether the text was cleaned, and how (ADR-0018). Raw text is always kept. */
enum class CleanupStatus { PENDING, COMPLETED, FAILED, SKIPPED }

/** Where the turn came from. A reader-typed turn is never presented as ASR output. */
enum class UtteranceSource { ASR, IMPORTED, MANUAL }

/** A raw decoder word on the absolute 16 kHz stream clock; the decoder may quantize to milliseconds. */
data class RawWordTiming(val text: String, val startSample: Long, val endSample: Long) {
    init { require(text.isNotBlank() && startSample >= 0 && endSample > startSample) }
}

/** One exactly timed word at its zero-based ordinal in the original decoder observations. */
data class IndexedRawWordTiming(val ordinal: Int, val timing: RawWordTiming) {
    init { require(ordinal >= 0) }
}

/**
 * A nonempty, incomplete set of decoder word clocks. Missing ordinals have no known interval.
 * Like the complete decoder clock, starts are nondecreasing; overlapping intervals are preserved.
 */
data class PartialRawWordTimings(val observationCount: Int, val words: List<IndexedRawWordTiming>) {
    init {
        require(words.isNotEmpty() && words.size < observationCount)
        require(words.last().ordinal < observationCount)
        require(words.zipWithNext().all { (previous, next) ->
            previous.ordinal < next.ordinal && previous.timing.startSample <= next.timing.startSample
        })
    }
}

/**
 * One finished piece of transcript: text, the stream it came from, its speaker label and its span.
 * The unit the session stores, displays and summarises.
 *
 * [text] is the raw ASR output and is never overwritten; [correctedText] is the reader's latest correction and
 * wins over [cleaned]. [hiddenByUser] removes a turn from the default transcript view without deleting its raw
 * audit record. Times are milliseconds from session start, which is what the meeting file's `HH:MM:SS` is
 * relative to.
 */
data class Utterance(
    val id: String,
    /**
     * The session this utterance belongs to. The store is an append-only JSONL across sessions, so a record
     * that cannot name its session cannot be attributed after a crash mid-write.
     */
    val sessionId: String,
    val stream: Stream,
    val speaker: SpeakerLabel,
    val text: String,
    val cleaned: String? = null,
    val cleanupStatus: CleanupStatus = CleanupStatus.PENDING,
    val startMs: Long,
    val endMs: Long,
    /** Set when a segment was dropped as an echo of the other stream (ADR-0018), with the reason. */
    val droppedReason: String? = null,
    /** A reader correction, applied after every later ASR re-decode and never written into [text]. */
    val correctedText: String? = null,
    /** Removed from the reader's view, notes and exports; still present for audit and undo. */
    val hiddenByUser: Boolean = false,
    val source: UtteranceSource = UtteranceSource.ASR,
    /** Optional complete raw word timings; cleanup and reader edits do not change them. */
    val rawWordTimings: List<RawWordTiming> = emptyList(),
    /** Exact but incomplete decoder clocks, never evidence of complete word alignment. */
    val partialRawWordTimings: PartialRawWordTimings? = null,
    /** Nearby sounds in absolute session milliseconds; their intervals need not fit inside the words. */
    val speechCues: List<SpeechCue> = emptyList()
) {
    val displayText: String get() = correctedText ?: cleaned ?: text
    /** `[HH:MM:SS]` relative to session start, the meeting file's transcript timestamp. */
    val stamp: String
        get() = "%02d:%02d:%02d".format(startMs / 3_600_000, (startMs / 60_000) % 60, (startMs / 1000) % 60)
}
