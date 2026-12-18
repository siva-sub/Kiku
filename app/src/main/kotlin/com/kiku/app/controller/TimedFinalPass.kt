package com.kiku.app.controller

import com.kiku.core.PartialRawWordTimings
import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.asr.StreamAudio
import com.kiku.pipeline.asr.TimedAsrSlot
import com.kiku.pipeline.diarize.SpeakerSpan
import com.kiku.pipeline.transcript.DecodeWindow
import com.kiku.pipeline.transcript.DecodeWindows
import com.kiku.pipeline.transcript.TimedTranscription

/** One finished line, ready to be written as an utterance. */
internal data class FinalLine(
    val id: String,
    val stream: Stream,
    val speaker: SpeakerLabel,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    /** Keep mic word attribution (including Unknown/Overlap), or Unknown on an unaligned mic window. */
    val micSpeakerResolvedByWords: Boolean = false,
    val rawWordTimings: List<RawWordTiming> = emptyList(),
    /** A raw-only window is displayable but cannot supply timed supersession evidence. */
    val hasVerifiedWordAlignment: Boolean = false,
    /** Separate audit evidence only; never a complete word lane or a replacement boundary. */
    val partialRawWordTimings: PartialRawWordTimings? = null
)

/**
 * The whole-stream final pass (ADR-0031) reads bounded PCM windows on the caller's finalization coroutine.
 * It partitions literal ASR text using verified word offsets, or keeps the untouched window text with only
 * coarse playback bounds. No sentence spans multiple decodes: the gap has neither raw text nor word evidence.
 * The caller owns the slot lifecycle.
 */
internal class TimedFinalPass(
    private val slot: TimedAsrSlot,
    private val onPhase: (String) -> Unit = {},
    private val onProgress: (Double) -> Unit = {}
) {
    /** [untrimmedPlayback] ignores VAD only for playback; trimmed windows must fit the captured source. */
    suspend fun decode(
        streams: List<StreamAudio>,
        spans: List<SpeechSpan>,
        diarization: List<SpeakerSpan>,
        micWords: TimedMeetingTurnSplitter? = null,
        untrimmedPlayback: Boolean = false
    ): List<FinalLine> {
        val spansByStream = spans.groupBy { it.stream }
        val plans = streams.map { audio ->
            audio to planWindows(audio, spansByStream[audio.stream].orEmpty(), untrimmedPlayback)
        }
        val total = plans.sumOf { (_, windows) -> windows.size }.coerceAtLeast(1)
        val playback = playbackSplitter(diarization)
        val unsplitMic = TimedMeetingTurnSplitter(emptyList())
        val lines = mutableListOf<FinalLine>()
        var done = 0
        for ((audio, windows) in plans) {
            val stream = audio.stream
            val streamName = stream.name.lowercase()
            val micSplitter = micWords.takeIf { stream == Stream.ME }
            val sentenceSplitter = if (stream == Stream.ME) unsplitMic else playback
            for ((windowIndex, window) in windows.withIndex()) {
                val samples = audio.audio.read(window.startSample, window.sampleCount)
                require(samples.size == window.sampleCount) {
                    "audio source returned ${samples.size} of ${window.sampleCount} samples for $stream"
                }
                onPhase("Decoding $streamName audio at ${window.startMs / 1_000}s")
                val timed = slot.transcribeTimed(samples)
                lines += windowLines(stream, windowIndex, window, timed, micSplitter, sentenceSplitter)
                done += 1
                onProgress(done.toDouble() / total)
            }
        }
        return lines.sortedWith(compareBy({ it.stream.ordinal }, { it.startMs }))
    }

    private fun planWindows(
        audio: StreamAudio,
        spans: List<SpeechSpan>,
        untrimmedPlayback: Boolean
    ): List<DecodeWindow> {
        val sampleCount = audio.audio.sampleCount
        if (untrimmedPlayback && audio.stream == Stream.THEM) return DecodeWindows.wholeCapture(sampleCount)
        return DecodeWindows.group(spans.map { span ->
            // Reject rather than letting decoding and supersession coverage use different bounds.
            require(span.startSample < span.endSample && span.endSample <= sampleCount) {
                "Invalid VAD bounds [${span.startSample}, ${span.endSample}) for ${audio.stream} ($sampleCount samples)"
            }
            DecodeWindows.Span(span.startSample, span.endSample)
        })
    }

    private fun windowLines(
        stream: Stream,
        windowIndex: Int,
        window: DecodeWindow,
        timed: TimedTranscription,
        micSplitter: TimedMeetingTurnSplitter?,
        sentenceSplitter: TimedMeetingTurnSplitter
    ): List<FinalLine> {
        if (timed.text.isBlank()) return emptyList()
        val turns = if (micSplitter != null) {
            micSplitter.split(timed, window.startSample, window.sampleCount)
        } else {
            sentenceSplitter.splitSentences(timed, window.startSample, window.sampleCount)
        }
        val streamName = stream.name.lowercase()
        val windowKey = "${window.startSample}-$windowIndex"
        if (turns.isNullOrEmpty()) {
            // A window placement is useful for playback, not for attributing words or coverage.
            val endMs = window.endSample / SAMPLES_PER_MS +
                if (window.endSample % SAMPLES_PER_MS == 0L) 0L else 1L
            val partial = sentenceSplitter.partialRawClock(timed, window.startSample, window.sampleCount)
            return listOf(FinalLine("$streamName-window-$windowKey", stream, SpeakerLabel.Unknown,
                timed.text, window.startMs, endMs, micSpeakerResolvedByWords = stream == Stream.ME,
                partialRawWordTimings = partial))
        }
        return turns.mapIndexed { index, turn ->
            val speaker = if (stream == Stream.ME && micSplitter == null) SpeakerLabel.You else turn.attribution.label()
            FinalLine("$streamName-word-$windowKey-$index", stream, speaker, turn.text, turn.startMs, turn.endMs,
                micSpeakerResolvedByWords = micSplitter != null,
                rawWordTimings = turn.words.map { word ->
                    RawWordTiming(word.text, window.startSample + word.startMs * SAMPLES_PER_MS,
                        window.startSample + word.endMs * SAMPLES_PER_MS)
                },
                hasVerifiedWordAlignment = true)
        }
    }

    private fun playbackSplitter(diarization: List<SpeakerSpan>): TimedMeetingTurnSplitter {
        val windows = mutableListOf<TimedMeetingTurnSplitter.SpeakerWindow>()
        val overlaps = mutableListOf<LongRange>()
        for (span in diarization) {
            if (span.startMs < 0 || span.endMs <= span.startMs || span.endMs > Long.MAX_VALUE / SAMPLES_PER_MS) continue
            val start = span.startMs * SAMPLES_PER_MS
            val end = span.endMs * SAMPLES_PER_MS
            if (span.speaker == SpeakerLabel.Overlap) overlaps += start until end
            else windows += TimedMeetingTurnSplitter.SpeakerWindow(start, end, span.speaker)
        }
        return TimedMeetingTurnSplitter(windows, overlaps)
    }

    private fun TimedMeetingTurnSplitter.Attribution.label(): SpeakerLabel = when (this) {
        is TimedMeetingTurnSplitter.Attribution.Speaker -> speaker
        TimedMeetingTurnSplitter.Attribution.Overlap -> SpeakerLabel.Overlap
        TimedMeetingTurnSplitter.Attribution.Unknown -> SpeakerLabel.Unknown
    }

    private companion object {
        const val SAMPLES_PER_MS = 16L
    }
}
