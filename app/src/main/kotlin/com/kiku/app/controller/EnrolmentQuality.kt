package com.kiku.app.controller

import com.kiku.pipeline.diarize.TurnEmbeddingWindow
import com.kiku.pipeline.speaker.EnrolmentPolicy
import com.kiku.pipeline.speaker.SpeakerEvidence

/** VAD-positive evidence only, measured in 16 kHz microphone samples on the enrolment worker. */
internal object EnrolmentQuality {
    const val SAMPLE_RATE_HZ = 16_000
    const val PROMPT_SAMPLES = 10 * SAMPLE_RATE_HZ
    const val PROMPTS = 3
    // Match the fixed WeSpeaker window; variable-length encoders can also consume these chunks.
    const val MAX_SPAN_SAMPLES = TurnEmbeddingWindow.MAX_SAMPLES
    private const val MIN_SPAN_SAMPLES = (EnrolmentPolicy.MIN_WINDOW_MS * SAMPLE_RATE_HZ / 1_000).toInt()
    private const val WINDOWS_PER_PROMPT = 3

    data class Span(val startSample: Int, val endSample: Int) {
        val durationMs: Long get() = (endSample - startSample).coerceAtLeast(0) * 1_000L / SAMPLE_RATE_HZ
        val prompt: Int get() = startSample / PROMPT_SAMPLES
    }

    /** Contiguous runs of VAD-positive chunks, in sample coordinates. */
    fun spans(
        decisions: List<Boolean>,
        chunkSamples: Int,
        sampleCount: Int = decisions.size * chunkSamples
    ): List<Span> {
        require(chunkSamples > 0) { "chunkSamples must be positive" }
        val result = mutableListOf<Span>()
        var start = -1
        decisions.forEachIndexed { index, speech ->
            if (speech && start < 0) start = index
            if (!speech && start >= 0) {
                result += Span(start * chunkSamples, minOf(index * chunkSamples, sampleCount))
                start = -1
            }
        }
        if (start >= 0) {
            result += Span(start * chunkSamples, minOf(decisions.size * chunkSamples, sampleCount))
        }
        return result.filter { it.endSample > it.startSample }
    }

    /**
     * Cut continuous speech at the same boundaries as the prompts. Three disjoint windows per prompt
     * bound inference and avoid counting the tail of a long span that a fixed-size encoder would crop.
     */
    fun usable(spans: List<Span>): List<Span> = buildList {
        repeat(PROMPTS) { prompt ->
            val start = prompt * PROMPT_SAMPLES
            val windows = mutableListOf<Span>()
            for (span in spans) {
                var cursor = maxOf(start, span.startSample)
                val end = minOf(start + PROMPT_SAMPLES, span.endSample)
                while (end - cursor >= MIN_SPAN_SAMPLES) {
                    val next = minOf(end, cursor + MAX_SPAN_SAMPLES)
                    windows += Span(cursor, next)
                    cursor = next
                }
            }
            addAll(windows.sortedByDescending { it.durationMs }.take(WINDOWS_PER_PROMPT).sortedBy { it.startSample })
        }
    }

    /** Reject invalid PCM or sustained saturation (one percent of samples at the PCM16 rails). */
    fun clean(samples: FloatArray): Boolean {
        var clipped = 0
        for (sample in samples) {
            if (!sample.isFinite()) return false
            if (sample <= -1f || sample >= 32767f / 32768f) clipped++
        }
        return clipped * 100 < samples.size
    }

    /** Preflight the clean windows; the policy repeats this check after speaker outliers are removed. */
    fun rejection(spans: List<Span>): String? = when {
        spans.map { it.prompt }.distinct().size < SpeakerEvidence.MIN_SEGMENTS ->
            "Speak for at least two prompts. Use full sentences and keep the microphone at a steady distance."
        spans.sumOf { it.durationMs } < SpeakerEvidence.NAMING_MS ->
            "Record at least six seconds of clear speech across the prompts."
        else -> null
    }

    /** A single bounded 16 kHz window for the prepared speaker model. */
    fun slice(samples: FloatArray, span: Span): FloatArray {
        val start = span.startSample.coerceIn(0, samples.size)
        val end = minOf(span.endSample, start + MAX_SPAN_SAMPLES, samples.size)
        return samples.copyOfRange(start, end)
    }
}
