package com.kiku.pipeline.asr

import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Utterance
import com.kiku.pipeline.diarize.SpeakerSpan

/** A VAD segment with the streaming pass's text. [span] is the identity both passes share. */
data class LiveSegment(
    val span: SpeechSpan,
    val text: String,
    /** A diarizer cluster index within the segment's stream, or null for a stream-only label. */
    val cluster: Long? = null,
    /** Optional transient voiced PCM, consumed on the inference worker, never persisted with a line. */
    val voicedAudio: FloatArray? = null,
    val sourceIndex: Int? = null,
    val unresolvedOverlap: Boolean = false,
    /** Only exclusive excerpts of an interrupted turn. Never identify, enrol or infer ownership. */
    val anonymousPrimary: Boolean = false,
    /** Zero-based, stream-local provider ID. Null unless explicitly requested and resolved. */
    val providerSpeaker: Int? = null,
    /** Earlier IDs the provider has now merged, for this stream only (old ID to canonical ID). */
    val providerSpeakerMerges: Map<Int, Int> = emptyMap(),
    /** Acoustic events on the session clock. Adjacent sounds may fall outside the spoken words. */
    val speechCues: List<SpeechCue> = emptyList(),
    /** Routed decoder that produced the retained words, not a preload, language vote or failed retry. */
    val decoderName: String? = null,
    /** Never match this turn, including by reading the original mixture in place of withheld PCM. */
    val voiceMatchingBlocked: Boolean = false,
) {
    /** A retry must replace the words and their source together, or abstain from both. */
    internal fun corrected(candidate: String, decoder: String): LiveSegment? {
        val words = candidate.trim()
        return if (words.isEmpty()) null else copy(text = words, decoderName = decoder)
    }
}

/**
 * A final-pass segment. The span is the same object identity as the live one, and [span.id] is the utterance
 * id the session stores, so a re-decode can replace text without renumbering citations (ADR-0007/0027).
 */
data class TranscribedSegment(
    val span: SpeechSpan,
    val text: String,
    val speaker: SpeakerLabel
) {
    fun toUtterance(sessionId: String): Utterance = Utterance(
        id = span.id,
        sessionId = sessionId,
        stream = span.stream,
        speaker = speaker,
        text = text,
        startMs = span.startMs,
        endMs = span.endMs
    )
}

/**
 * Everything one two-pass run produced. [live] is kept for diagnostics and for the UI's "final pass running"
 * state; the meeting file is written from [final], which always carries the same spans and ids.
 */
data class TwoPassResult(
    val live: List<LiveSegment>,
    val final: List<TranscribedSegment>,
    val spans: List<SpeechSpan>,
    val diarization: List<SpeakerSpan>
)
