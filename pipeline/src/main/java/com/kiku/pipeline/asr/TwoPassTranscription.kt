package com.kiku.pipeline.asr

import com.kiku.core.Stream
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.diarize.SpeakerSpan

/**
 * Runs ADR-0004's two passes over captured streams, in the one order the fit budget allows (ADR-0005):
 *
 * 1. prepare VAD, then the live recogniser;
 * 2. stream every stream through VAD and the live recogniser, collecting the accepted spans;
 * 3. close the live recogniser **fully**, and close VAD;
 * 4. if a diarizer is supplied, prepare it, label the remote stream's accepted spans, and close it;
 * 5. prepare the final recogniser only now, and re-decode the exact spans from step 2;
 * 6. close the final recogniser.
 *
 * The spans are never re-derived, so a segment's id and start/end samples are identical in both passes.
 * Opting into [AsrAudioRouting.CAPTURED_PCM] skips VAD entirely and uses full-clock fixed inference windows
 * instead. These windows do not identify voice or turns. The final pass carries the trailing words of the
 * previous final segment on the same stream as
 * [AsrSlot.transcribe]'s `previousContext`; an adapter that cannot prompt ignores it rather than faking one.
 *
 * This class owns the VAD, live, diarizer and final slot lifecycles (prepare/close) but not their leases: the
 * caller keeps the model files alive until [run] returns. It is not thread-safe and runs on the session's
 * transcription worker.
 */
class TwoPassTranscription(
    private val sessionId: String,
    private val live: StreamingAsrSlot,
    private val final: AsrSlot,
    private val vad: VadSlot,
    private val liveSlots: LiveSlotFactory = LiveSlotFactory { live },
    private val options: AsrOptions = AsrOptions.FOR_MEETING,
    private val diarizer: DiarizationSlot? = null,
    private val previousContextWords: Int = TrailingWords.DEFAULT_COUNT,
    private val minSpeechSamples: Int = VadSegmenter.MIN_SPEECH_SAMPLES,
    private val maxSegmentSamples: Int = VadSegmenter.MAX_SEGMENT_SAMPLES,
    private val silenceTimeoutMs: Int = VadSegmenter.DEFAULT_SILENCE_TIMEOUT_MS,
    private val onPartial: (Stream, String, String) -> Unit = { _, _, _ -> },
    private val onLiveSegment: (Stream, LiveSegment) -> Unit = { _, _ -> },
    private val onPhase: (String) -> Unit = {},
    private val audioRouting: AsrAudioRouting = AsrAudioRouting.VAD_GATED,
) {
    init {
        require(previousContextWords >= 0) { "previousContextWords must not be negative" }
        if (audioRouting == AsrAudioRouting.VAD_GATED) {
            require(minSpeechSamples > 0) { "minSpeechSamples must be positive" }
            require(maxSegmentSamples > minSpeechSamples) { "maxSegmentSamples must exceed the minimum" }
            require(silenceTimeoutMs >= 0) { "silenceTimeoutMs must not be negative" }
        } else {
            require(maxSegmentSamples > 0) { "maxSegmentSamples must be positive" }
        }
    }

    suspend fun run(streams: List<StreamAudio>): TwoPassResult {
        require(streams.isNotEmpty()) { "a session needs at least one stream" }
        require(streams.map { it.stream }.distinct().size == streams.size) {
            "each stream may appear only once: ${streams.map { it.stream }}"
        }

        val liveSegments = mutableListOf<LiveSegment>()
        val accepted = mutableListOf<SpeechSpan>()

        val gated = audioRouting == AsrAudioRouting.VAD_GATED
        if (gated) {
            onPhase(PHASE_VAD_PREPARE)
            vad.prepare({ onPhase("$PHASE_VAD_PREPARE: $it") }, {})
        }
        try {
            onPhase(PHASE_LIVE_PREPARE)
            live.prepare({ onPhase("$PHASE_LIVE_PREPARE: $it") }, {})
            val slots = streams.map { liveSlots.forStream(it.stream) }
            val distinct = mutableListOf<StreamingAsrSlot>()
            for (slot in slots) if (distinct.none { it === slot }) distinct += slot
            try {
                streams.forEachIndexed { index, streamAudio ->
                    if (gated && index > 0) vad.reset()
                    val pass = LivePass(
                        sessionId = sessionId,
                        stream = streamAudio.stream,
                        slot = slots[index],
                        vad = vad,
                        onPartial = onPartial,
                        minSpeechSamples = minSpeechSamples,
                        maxSegmentSamples = maxSegmentSamples,
                        silenceTimeoutMs = silenceTimeoutMs,
                        audioRouting = audioRouting,
                    )
                    pass.begin()
                    var offset = 0L
                    while (offset < streamAudio.audio.sampleCount) {
                        val want = minOf(READ_SAMPLES.toLong(), streamAudio.audio.sampleCount - offset).toInt()
                        val samples = streamAudio.audio.read(offset, want)
                        if (!gated) {
                            require(samples.size in 1..want) { "Audio source did not supply contiguous captured PCM" }
                        }
                        if (samples.isEmpty()) break
                        for (segment in pass.accept(samples, startSample = offset)) {
                            record(segment, liveSegments, accepted)
                        }
                        offset += samples.size
                    }
                    for (segment in pass.finish()) record(segment, liveSegments, accepted)
                }
            } finally {
                onPhase(PHASE_LIVE_CLOSE)
                for (slot in distinct) if (slot !== live) slot.close()
                live.close()
            }
        } finally {
            if (gated) {
                onPhase(PHASE_VAD_CLOSE)
                vad.close()
            }
        }

        val diarization = labelRemoteStream(streams, accepted)
        val finalSegments = FinalPass(final, options, previousContextWords, onPhase)
            .decode(streams, accepted, diarization)
        return TwoPassResult(
            live = liveSegments.toList(),
            final = finalSegments,
            spans = accepted.toList(),
            diarization = diarization
        )
    }

    private fun record(
        segment: LiveSegment,
        liveSegments: MutableList<LiveSegment>,
        accepted: MutableList<SpeechSpan>
    ) {
        liveSegments += segment
        accepted += segment.span
        onLiveSegment(segment.span.stream, segment)
    }

    /**
     * Diarization is optional and runs only on the remote stream. Loading the whole remote stream is the
     * frozen [DiarizationSlot] contract; a two-hour session at 16 kHz is 115 M samples, so callers that cannot
     * afford that should omit the diarizer rather than claim speaker labels.
     */
    private suspend fun labelRemoteStream(
        streams: List<StreamAudio>,
        accepted: List<SpeechSpan>
    ): List<SpeakerSpan> {
        val slot = diarizer ?: return emptyList()
        val remote = streams.firstOrNull { it.stream == Stream.THEM } ?: return emptyList()
        val remoteSpans = accepted.filter { it.stream == Stream.THEM }
        if (remoteSpans.isEmpty()) return emptyList()
        require(remote.audio.sampleCount <= Int.MAX_VALUE) {
            "remote stream too long to diarize with the frozen FloatArray contract"
        }
        val samples = remote.audio.read(0, remote.audio.sampleCount.toInt())
        require(samples.size.toLong() == remote.audio.sampleCount) {
            "audio source returned ${samples.size} of ${remote.audio.sampleCount} remote samples"
        }
        onPhase(PHASE_DIARIZER_PREPARE)
        slot.prepare({ onPhase("$PHASE_DIARIZER_PREPARE: $it") }, {})
        return try {
            slot.labelSession(samples, remoteSpans.map { it.sampleRange() })
        } finally {
            onPhase(PHASE_DIARIZER_CLOSE)
            slot.close()
        }
    }

    companion object {
        /** One second per read keeps the tape adapter's buffer bounded regardless of meeting length. */
        private const val READ_SAMPLES = 16_000

        const val PHASE_VAD_PREPARE = "vad.prepare"
        const val PHASE_VAD_CLOSE = "vad.close"
        const val PHASE_LIVE_PREPARE = "live.prepare"
        const val PHASE_LIVE_CLOSE = "live.close"
        const val PHASE_DIARIZER_PREPARE = "diarizer.prepare"
        const val PHASE_DIARIZER_CLOSE = "diarizer.close"
        const val PHASE_FINAL_PREPARE = "final.prepare"
        const val PHASE_FINAL_CLOSE = "final.close"
    }
}
