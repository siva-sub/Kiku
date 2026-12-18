package com.kiku.pipeline.asr

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.pipeline.diarize.SpeakerAttribution
import com.kiku.pipeline.diarize.SpeakerSpan

/**
 * Re-decodes saved VAD spans with the accuracy-tier model only.
 *
 * This is the final half of [TwoPassTranscription] exposed on its own: capture has already produced
 * [SpeechSpan]s and stored the audio, so no live model or VAD is needed. Ids and start/end samples come from
 * the spans, never from this pass, which is what keeps citations stable (ADR-0004/0007).
 *
 * The model is prepared and closed inside [decode]; runs on the session's single final-pass worker.
 */
class FinalPass(
    private val final: AsrSlot,
    private val options: AsrOptions = AsrOptions.FOR_MEETING,
    private val previousContextWords: Int = TrailingWords.DEFAULT_COUNT,
    private val onPhase: (String) -> Unit = {},
    private val onProgress: (Double) -> Unit = {}
) {
    init {
        require(previousContextWords >= 0) { "previousContextWords must not be negative" }
    }

    suspend fun decode(
        streams: List<StreamAudio>,
        spans: List<SpeechSpan>,
        diarization: List<SpeakerSpan> = emptyList()
    ): List<TranscribedSegment> {
        require(streams.isNotEmpty()) { "final decode needs at least one stream" }
        require(streams.map { it.stream }.distinct().size == streams.size) {
            "each stream may appear only once: ${streams.map { it.stream }}"
        }
        val available = streams.map { it.stream }.toSet()
        val unknown = spans.map { it.stream }.distinct().filterNot { it in available }
        require(unknown.isEmpty()) { "no audio supplied for stream(s) $unknown" }

        val byStream = spans.groupBy { it.stream }
        val total = byStream.values.sumOf { it.size }.coerceAtLeast(1)
        var processed = 0
        val result = mutableListOf<TranscribedSegment>()
        onPhase(PREPARE)
        final.prepare({ onPhase("$PREPARE: $it") }, {})
        try {
            for (streamAudio in streams) {
                var context: String? = null
                for (span in byStream[streamAudio.stream].orEmpty()) {
                    val segment = decodeSpan(streamAudio, span, context, diarization)
                    result += segment
                    processed += 1
                    onProgress(processed.toDouble() / total)
                    context = TrailingWords.last(segment.text, previousContextWords).ifBlank { null }
                }
            }
        } finally {
            onPhase(CLOSE)
            final.close()
        }
        return result
    }

    private suspend fun decodeSpan(
        streamAudio: StreamAudio,
        span: SpeechSpan,
        context: String?,
        diarization: List<SpeakerSpan>
    ): TranscribedSegment {
        val samples = streamAudio.audio.read(span.startSample, span.sampleCount)
        require(samples.size == span.sampleCount) {
            "audio source returned ${samples.size} of ${span.sampleCount} samples for ${span.id}"
        }
        val text = final.transcribe(samples, context, options)
        val speaker = when (span.stream) {
            Stream.ME -> SpeakerLabel.You
            Stream.THEM -> SpeakerAttribution.labelFor(span, diarization, SpeakerLabel.Them)
        }
        return TranscribedSegment(span, text, speaker)
    }

    companion object {
        const val PREPARE = "final.prepare"
        const val CLOSE = "final.close"
    }
}
