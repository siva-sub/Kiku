package com.kiku.pipeline.asr

import com.kiku.core.Stream

private val NO_DRAFT: (Stream, String, String) -> Unit = { _, _, _ -> }

/**
 * Drives one stream's live recogniser; VAD segmentation remains the default.
 *
 * The recogniser's own endpointing is deliberately not consulted. The opt-in captured-PCM policy emits
 * bounded contiguous windows without consulting VAD; they are not speech boundaries or speaker turns.
 * [StreamingAsrSlot.startStream] is called once per stream. Both routing policies reuse the emitted spans
 * in the final pass.
 *
 * [onPartial] replaces the draft for a stream and span. Blank lookahead cannot withdraw readable words.
 * A committed segment supersedes its draft;
 * a discarded VAD span or a provider returning no turns clears it with an empty draft instead.
 *
 * For simultaneous ME+THEM capture create one `LivePass` per stream, each with its own forked
 * [StreamingAsrSlot] and its own [VadSlot] instance, and feed each pass that stream's samples. The shared
 * recognizer serialises decode internally, so interleaved calls cannot contaminate decoder state.
 *
 * [silenceTimeoutMs] is the recording setting "Silence before a segment ends". Zero disables closure on
 * silence; the twelve-second forced final still applies. The default is five seconds.
 *
 * Runs on the single capture/inference worker for [stream].
 */
class LivePass(
    sessionId: String,
    private val stream: Stream,
    private val slot: StreamingAsrSlot,
    vad: VadChunkClassifier,
    private val onPartial: (Stream, String, String) -> Unit = NO_DRAFT,
    minSpeechSamples: Int = VadSegmenter.MIN_SPEECH_SAMPLES,
    maxSegmentSamples: Int = VadSegmenter.MAX_SEGMENT_SAMPLES,
    silenceTimeoutMs: Int = VadSegmenter.DEFAULT_SILENCE_TIMEOUT_MS,
    audioRouting: AsrAudioRouting = AsrAudioRouting.VAD_GATED,
    private val overlap: OverlapReplay? = null,
    private val worker: BufferedSpeechWorker? = null,
    private val regionalFinals: RegionalFinals? = null,
    // Only OverlapReplay may opt an already split track into refinement without another detector.
    private val verifier: SelectiveVerifier? = null,
) {
    private val segmenter = if (audioRouting == AsrAudioRouting.VAD_GATED) {
        VadSegmenter(
            sessionId = sessionId,
            stream = stream,
            classifier = vad,
            minSpeechSamples = minSpeechSamples,
            maxSegmentSamples = maxSegmentSamples,
            silenceTimeoutMs = silenceTimeoutMs,
        )
    } else null
    private val captured = if (audioRouting == AsrAudioRouting.CAPTURED_PCM) {
        require(maxSegmentSamples > 0) { "maxSegmentSamples must be positive" }
        CapturedPcmPass(sessionId, stream, slot, maxSegmentSamples, ::draft)
    } else null
    private var openId: String? = null
    private var draftId: String? = null

    suspend fun begin() {
        slot.startStream()
        draftId = null
        worker?.beginStream(stream)
    }

    suspend fun accept(samples: FloatArray, startSample: Long? = null): List<LiveSegment> =
        captured?.accept(samples, startSample) ?: drain(checkNotNull(segmenter).accept(samples, startSample))

    suspend fun finish(): List<LiveSegment> {
        val last = captured?.finish() ?: drain(checkNotNull(segmenter).finish(), sealing = true)
        return if (worker == null) last else last + worker.finishStream(stream)
    }

    private fun draft(stream: Stream, id: String, text: String) {
        // Keep the first notification for each window; only explicit discards may clear it later.
        if (draftId == id && text.isBlank()) return
        draftId = id
        onPartial(stream, id, text)
    }

    private suspend fun feed(samples: FloatArray, voicedTail: Int): String =
        if (slot is SpecialistAsr) {
            // Separated tracks and other replay-only passes have no reader for speculative drafts.
            val preview = onPartial !== NO_DRAFT && worker?.preview != false
            slot.accept(samples, voicedTail, preview = preview, worker = worker)
        } else slot.accept(samples)

    private suspend fun drain(
        events: List<VadSegmentEvent>, sealing: Boolean = false
    ): List<LiveSegment> {
        val completed = mutableListOf<LiveSegment>()
        if (worker != null) completed += worker.poll()
        for (event in events) {
            when (event) {
                is VadSegmentEvent.Start -> {
                    openId = event.id
                    draft(stream, event.id, feed(event.samples, event.voicedTail))
                }

                is VadSegmentEvent.Audio -> {
                    if (event.id == openId) {
                        draft(stream, event.id, feed(event.samples, event.voicedTail))
                    }
                }

                is VadSegmentEvent.End -> {
                    completed += complete(event.span, sealing)
                    openId = null
                }

                is VadSegmentEvent.Discarded -> {
                    if (event.id == openId) {
                        slot.resetStream()
                        onPartial(stream, event.id, "")
                        openId = null
                    }
                }
            }
        }
        return completed
    }

    private suspend fun complete(span: SpeechSpan, sealing: Boolean): List<LiveSegment> {
        if (slot is ProviderStreamingAsr) {
            val turns = slot.finishTurns(span)
            if (turns.isEmpty()) onPartial(stream, span.id, "")
            return turns
        }
        if (slot !is SpecialistAsr) return listOf(LiveSegment(span, slot.finishSegment()))
        val voiced = slot.voicedAudio()
        val audio = if (overlap != null || verifier != null) slot.replayAudio(span) else null
        val final = slot.finishRouted()
        val live = LiveSegment(span, final.text, voicedAudio = voiced,
            decoderName = final.route.decoderName.takeIf { final.text.isNotBlank() })
        if (audio == null) return listOf(live)
        if (overlap == null) {
            // Already on the worker, inside a separated or handoff track. Never recursively separate.
            return listOf(verifier?.retry(live, audio, final, slot) ?: live)
        }
        if (worker == null) return overlap.resolve(live, audio, slot, final, regionalFinals)
        val queued = SpeechProgress(span.id, span.startMs, final.text, SpeechStage.FINALIZING, span.stream)
        worker.onProgress(queued)
        return worker.submit(sealing, firstPass = live) { report ->
            overlap.resolve(live, audio, slot, final, regionalFinals) { stage ->
                report(queued.copy(stage = stage))
            }
        }
    }
}
