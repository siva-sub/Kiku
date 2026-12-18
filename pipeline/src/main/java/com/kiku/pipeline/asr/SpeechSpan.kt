package com.kiku.pipeline.asr

import com.kiku.core.Stream

/** Explicit policy for how captured PCM reaches the live and final passes. */
enum class AsrAudioRouting { VAD_GATED, CAPTURED_PCM }

/**
 * Classifies one exact VAD chunk as speech or not. The Silero adapter in `ml/` is the production
 * implementation; tests provide a scripted one, so the segmentation state machine is verified without a model.
 */
fun interface VadChunkClassifier {
    /** [chunk] is always exactly [VadSegmenter.CHUNK_SAMPLES] samples, 16 kHz mono. */
    fun isSpeech(chunk: FloatArray): Boolean
}

/**
 * An inference span on the original absolute 16 kHz sample clock, reused by both passes.
 *
 * For [AsrAudioRouting.VAD_GATED], [voicedSamples] excludes preroll and trailing silence, and [endSample]
 * is the end of the last voiced chunk. A qualified utterance can continue over a forced cut.
 * For [AsrAudioRouting.CAPTURED_PCM], the entire window is audio, not necessarily speech; `voicedSamples`
 * is zero because voicing is unmeasured. Neither end of that window is an inferred speaker boundary.
 */
data class SpeechSpan(
    val id: String,
    val stream: Stream,
    val startSample: Long,
    val endSample: Long,
    val voicedSamples: Int,
    val boundaryOrigin: AsrAudioRouting = AsrAudioRouting.VAD_GATED,
) {
    init {
        require(startSample >= 0) { "startSample must not be negative" }
        require(endSample >= startSample) { "endSample must not precede startSample" }
        require(voicedSamples >= 0) { "voicedSamples must not be negative" }
    }

    val sampleCount: Int get() = (endSample - startSample).toInt()
    val startMs: Long get() = startSample * 1_000L / VadSegmenter.SAMPLE_RATE_HZ
    val endMs: Long get() = endSample * 1_000L / VadSegmenter.SAMPLE_RATE_HZ

    /** Half-open range, which is what [com.kiku.pipeline.diarize.DiarizationSlot.labelSession] expects. */
    fun sampleRange(): LongRange = startSample until endSample
}

/** What the segmenter emits while audio is pushed. */
sealed interface VadSegmentEvent {
    /**
     * A segment opened. [samples] already contains the preroll and the chunk that triggered the start, so a
     * live recogniser can be handed the first audio immediately.
     */
    data class Start(
        val id: String,
        val startSample: Long,
        val samples: FloatArray,
        val voicedTail: Int = samples.size,
    ) : VadSegmentEvent

    /** More audio for the open segment, in timeline order. Silence within an open segment is included so the
     * live decoder sees the pause, but it never extends [SpeechSpan.endSample]. */
    data class Audio(
        val id: String,
        val samples: FloatArray,
        val voicedTail: Int = samples.size,
    ) : VadSegmentEvent

    /** A qualified segment or its voiced forced-cap continuation is finished. */
    data class End(val span: SpeechSpan) : VadSegmentEvent

    /** The segment closed without reaching one second of voiced audio; no transcript may be emitted. */
    data class Discarded(
        val id: String,
        val startSample: Long,
        val endSample: Long,
    ) : VadSegmentEvent
}
