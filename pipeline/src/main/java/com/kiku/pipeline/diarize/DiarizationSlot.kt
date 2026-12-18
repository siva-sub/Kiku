package com.kiku.pipeline.diarize

import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel

/** One labelled span of the remote stream, in milliseconds from session start. */
data class SpeakerSpan(val startMs: Long, val endMs: Long, val speaker: SpeakerLabel)

/**
 * Speaker attribution inside the remote stream only (ADR-0006). Never called on the microphone stream:
 * that stream is one person by construction, and diarizing it only adds error.
 */
interface DiarizationSlot {

    val displayName: String

    fun status(): SlotStatus

    suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit)

    /**
     * Label a whole session's remote audio after the fact — the default path, because the meeting file only
     * needs labels on the final transcript and the offline stack is a tenth of the size.
     *
     * [samples] is the concatenated remote stream at 16 kHz mono; [segments] are the VAD spans in the same
     * timebase, which is what makes alignment exact rather than inferred.
     */
    suspend fun labelSession(samples: FloatArray, segments: List<LongRange>): List<SpeakerSpan>

    fun close()
}

/**
 * A streaming diarizer, for the optional live speaker turns (ADR-0006). Push audio, read spans.
 * The cluster index is mapped with [SpeakerLabel.forCluster] and never by current cluster count.
 */
interface StreamingDiarizationSlot : DiarizationSlot {
    suspend fun accept(samples: FloatArray): List<SpeakerSpan>
}
