package com.kiku.pipeline.asr

import com.kiku.core.SpeechCue
import com.kiku.pipeline.gateway.AsrTurn

/** A streaming recogniser with independent, provider-timed turns inside one local VAD segment. */
interface ProviderStreamingAsr : StreamingAsrSlot {
    suspend fun finishTurns(span: SpeechSpan): List<LiveSegment>
}

/**
 * Streaming clocks count only transmitted samples, including preroll and trailing silence. Translate
 * against this segment’s first transmitted sample, not wall time or the preceding voiced VAD end.
 */
internal class LiveCommit(
    val text: String,
    private val socketStart: Long,
    private val turns: List<AsrTurn>,
    private val merges: Map<Int, Int>,
) {
    fun segments(span: SpeechSpan): List<LiveSegment> {
        fun fallback() = listOf(LiveSegment(span, text, providerSpeakerMerges = merges,
            speechCues = turns.flatMap { it.sessionCues(span) }))
        if (turns.none { it.speaker != null }) return fallback()
        // Never trade words for labels if even one result was not timed or aligned.
        if (turns.joinToString("") { it.text }.withoutSpaces() != text.withoutSpaces()) return fallback()
        var previousStart = 0L
        return turns.mapIndexed { index, turn ->
            val start = relativeSample(turn.startMs, span)
            val end = relativeSample(turn.endMs, span)
            if (start < previousStart || end <= start || turn.text.isBlank()) return fallback()
            previousStart = start
            val part = span.copy(
                id = if (index == 0) span.id else "${span.id}/turn-$index",
                startSample = span.startSample + start,
                endSample = span.startSample + end,
                voicedSamples = minOf(span.voicedSamples, (end - start).toInt()),
            )
            LiveSegment(
                part, turn.text, providerSpeaker = merges[turn.speaker] ?: turn.speaker,
                providerSpeakerMerges = if (index == 0) merges else emptyMap(),
                speechCues = turn.sessionCues(span),
            )
        }
    }

    private fun AsrTurn.sessionCues(span: SpeechSpan): List<SpeechCue> {
        fun clock(ms: Long) = (span.startSample + relativeSample(ms, span)) / (VadSegmenter.SAMPLE_RATE_HZ / 1_000L)
        return speechCues.mapNotNull { cue ->
            val start = clock(cue.startMs)
            val end = clock(cue.endMs)
            if (end > start) cue.copy(startMs = start, endMs = end) else null
        }
    }

    private fun String.withoutSpaces() = filterNot(Char::isWhitespace)

    private fun relativeSample(ms: Long, span: SpeechSpan): Long {
        val samplesPerMs = VadSegmenter.SAMPLE_RATE_HZ / 1_000L
        val absolute = ms.coerceIn(0L, Long.MAX_VALUE / samplesPerMs) * samplesPerMs
        return (absolute - socketStart).coerceIn(0L, span.sampleCount.toLong())
    }
}
