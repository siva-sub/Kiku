package com.kiku.pipeline.asr

import com.kiku.core.Stream

/**
 * Turns a stream of arbitrarily-sized audio pushes into the bounded VAD segments ADR-0004 specifies.
 *
 * The contract is deliberately sample-driven rather than callback-driven: [accept] returns everything that
 * happened while that audio was consumed, so no boundary can be delivered out of order and a test can assert
 * the whole timeline at once.
 *
 * Bounds, all from OpenOats' `StreamingTranscriber` behaviour plus Kiku's endpoint setting:
 * - the classifier sees exact [CHUNK_SAMPLES] (4096 = 256 ms) chunks;
 * - a start carries [PREROLL_CHUNKS] of audio from before the trigger, so the first phoneme is not clipped;
 * - a new span needs [MIN_SPEECH_SAMPLES] (1 s) of *voiced* audio; a voiced continuation of an accepted
 *   forced-cap span does not have to prove that minimum again;
 * - continuous speech is cut at [MAX_SEGMENT_SAMPLES] (12 s), and the remainder of the cut chunk starts the
 *   next span at the exact split sample;
 * - an open span closes only after [silenceTimeoutMs] of consecutive silence. Zero disables silence closure;
 *   the 12 s forced final still applies. The default is 5 s, matching the recording settings' "Silence before
 *   a segment ends" control.
 *
 * This class is not thread-safe. It runs on the single capture/inference worker for its stream.
 */
class VadSegmenter(
    private val sessionId: String,
    private val stream: Stream,
    private val classifier: VadChunkClassifier,
    private val minSpeechSamples: Int = MIN_SPEECH_SAMPLES,
    private val maxSegmentSamples: Int = MAX_SEGMENT_SAMPLES,
    private val prerollChunks: Int = PREROLL_CHUNKS,
    silenceTimeoutMs: Int = DEFAULT_SILENCE_TIMEOUT_MS,
) {
    init {
        require(minSpeechSamples > 0) { "minSpeechSamples must be positive" }
        require(maxSegmentSamples > minSpeechSamples) { "maxSegmentSamples must exceed the minimum" }
        require(prerollChunks >= 0) { "prerollChunks must not be negative" }
        require(silenceTimeoutMs >= 0) { "silenceTimeoutMs must not be negative" }
    }

    private val silenceTimeoutSamples = silenceTimeoutMs.toLong() * SAMPLE_RATE_HZ / 1_000L

    private data class AudioChunk(val startSample: Long, val samples: FloatArray)
    private data class OpenSegment(
        val id: String,
        val startSample: Long,
        var lastVoicedEnd: Long,
        var voicedSamples: Int,
        var silentSamples: Long,
        val qualifiedContinuation: Boolean,
    ) {
        fun span(stream: Stream): SpeechSpan =
            SpeechSpan(id, stream, startSample, lastVoicedEnd, voicedSamples)
    }

    private val pending = FloatArray(CHUNK_SAMPLES)
    private var pendingCount = 0
    private var pendingStartSample = 0L
    private var nextSample = 0L
    private var started = false
    private val preroll = ArrayDeque<AudioChunk>()
    private var open: OpenSegment? = null
    /** A one-shot handoff at a forced cap; any intervening unvoiced chunk or finish cancels it. */
    private var qualifiedContinuationStart: Long? = null

    /** The span currently receiving audio, or null between utterances. For diagnostics and tests. */
    val openSpan: SpeechSpan? get() = open?.span(stream)

    /**
     * Consume [samples], returning every boundary crossed while doing so. The returned audio slices are copies:
     * a caller may retain them after the source buffer is recycled, which capture does constantly.
     *
     * [startSample] is the stream's absolute sample position for the first sample, when capture supplies one
     * (ME and THEM share a session clock). It must be contiguous with the prior accepted audio; a gap is a
     * caller bug, not something to compress silently.
     */
    fun accept(samples: FloatArray, startSample: Long? = null): List<VadSegmentEvent> {
        if (samples.isEmpty()) return emptyList()
        if (startSample != null) alignTo(startSample)
        require(nextSample <= Long.MAX_VALUE - samples.size) { "Capture sample clock overflow" }
        started = true
        val events = mutableListOf<VadSegmentEvent>()
        var offset = 0
        while (offset < samples.size) {
            if (pendingCount == 0) pendingStartSample = nextSample
            val take = minOf(CHUNK_SAMPLES - pendingCount, samples.size - offset)
            System.arraycopy(samples, offset, pending, pendingCount, take)
            pendingCount += take
            offset += take
            nextSample += take
            if (pendingCount == CHUNK_SAMPLES) {
                processChunk(pendingStartSample, pending.copyOf(), CHUNK_SAMPLES, events)
                pendingCount = 0
            }
        }
        return events
    }

    /**
     * Flush the stream. A partial final chunk is zero-padded only to satisfy the classifier; the span ends at
     * the last voiced sample, so a transcript never claims audio that was never captured.
     */
    fun finish(): List<VadSegmentEvent> {
        val events = mutableListOf<VadSegmentEvent>()
        if (pendingCount > 0) {
            val length = pendingCount
            val padded = FloatArray(CHUNK_SAMPLES)
            pending.copyInto(padded, endIndex = length)
            processChunk(pendingStartSample, padded, length, events)
            pendingCount = 0
        }
        finishOpen(keepPreroll = false, events)
        qualifiedContinuationStart = null
        preroll.clear()
        started = false
        return events
    }

    private fun processChunk(
        chunkStart: Long,
        audio: FloatArray,
        length: Int,
        events: MutableList<VadSegmentEvent>
    ) {
        if (length <= 0) return
        val speech = classifier.isSpeech(audio)
        val current = open
        if (speech) {
            // Prefer the adjacent short pause over splitting a resumed syllable across two decoders.
            val paused = current?.takeIf { it.silentSamples == CHUNK_SAMPLES.toLong() && qualifies(it) }
            if (paused != null && chunkStart + length - paused.startSample > maxSegmentSamples) {
                finishOpen(keepPreroll = true, events)
                qualifiedContinuationStart = chunkStart
            } else if (current != null) {
                current.silentSamples = 0
                preroll.clear() // Older silence is no longer contiguous with any future start.
            }
            appendUpToCap(chunkStart, audio, length, voiced = true, events = events)
            return
        }

        qualifiedContinuationStart = null
        rememberPreroll(AudioChunk(chunkStart, audio.copyOf(length)))
        if (current == null) return
        current.silentSamples += length
        appendUpToCap(chunkStart, audio, length, voiced = false, events = events)
        if (open === current && silenceTimeoutSamples > 0 && current.silentSamples >= silenceTimeoutSamples) {
            finishOpen(keepPreroll = true, events)
        }
    }

    /** Take only real captured samples, and close immediately even if the cap ends exactly at a chunk edge. */
    private fun appendUpToCap(
        fromSample: Long,
        audio: FloatArray,
        length: Int,
        voiced: Boolean,
        events: MutableList<VadSegmentEvent>
    ) {
        var offset = 0
        while (offset < length) {
            val position = fromSample + offset
            val active = open
            if (active == null && !voiced) return
            offset += if (active == null) {
                startVoiced(position, audio, offset, length - offset, events)
            } else {
                append(active, position, audio, offset, length - offset, voiced, events)
            }

            val segment = checkNotNull(open)
            val next = fromSample + offset
            if (next - segment.startSample == maxSegmentSamples.toLong()) {
                val mayContinue = voiced && segment.lastVoicedEnd == next && qualifies(segment)
                // A quiet block straddling the cap is still valid preroll for the next onset.
                finishOpen(keepPreroll = !voiced, events)
                qualifiedContinuationStart = if (mayContinue) next else null
            }
        }
    }

    private fun startVoiced(
        position: Long,
        audio: FloatArray,
        offset: Int,
        length: Int,
        events: MutableList<VadSegmentEvent>
    ): Int {
        val take = minOf(length, maxSegmentSamples)
        val inherited = qualifiedContinuationStart == position
        qualifiedContinuationStart = null
        val before = takePreroll(position, maxSegmentSamples - take)
        preroll.clear()
        val start = position - before.size
        val initial = before.copyOf(before.size + take)
        System.arraycopy(audio, offset, initial, before.size, take)
        val segment = OpenSegment(spanId(sessionId, stream, start), start, position + take, take,
            silentSamples = 0, qualifiedContinuation = inherited)
        open = segment
        events += VadSegmentEvent.Start(segment.id, start, initial, take)
        return take
    }

    private fun append(
        segment: OpenSegment,
        position: Long,
        audio: FloatArray,
        offset: Int,
        length: Int,
        voiced: Boolean,
        events: MutableList<VadSegmentEvent>
    ): Int {
        val remainingAtCap = maxSegmentSamples.toLong() - (position - segment.startSample)
        check(remainingAtCap > 0) { "VAD buffer crossed a completed cap" }
        val take = minOf(length.toLong(), remainingAtCap).toInt()
        events += VadSegmentEvent.Audio(segment.id, audio.copyOfRange(offset, offset + take), if (voiced) take else 0)
        if (voiced) {
            segment.lastVoicedEnd = position + take
            segment.voicedSamples += take
        }
        return take
    }

    /** Keep the newest contiguous preroll only, leaving space for the classified speech at short custom caps. */
    private fun takePreroll(position: Long, budget: Int): FloatArray {
        val extent = minOf(budget.toLong(), preroll.sumOf { it.samples.size.toLong() }).toInt()
        val retained = FloatArray(extent)
        var remaining = extent
        for (chunk in preroll.asReversed()) {
            if (remaining == 0) break
            check(chunk.startSample + chunk.samples.size == position - (extent - remaining)) {
                "VAD preroll is not contiguous with speech"
            }
            val take = minOf(remaining, chunk.samples.size)
            System.arraycopy(chunk.samples, chunk.samples.size - take, retained, remaining - take, take)
            remaining -= take
        }
        return retained
    }

    private fun qualifies(segment: OpenSegment): Boolean = segment.voicedSamples > 0 &&
        (segment.voicedSamples >= minSpeechSamples || segment.qualifiedContinuation)

    private fun finishOpen(keepPreroll: Boolean, events: MutableList<VadSegmentEvent>) {
        val segment = open ?: return
        open = null
        val span = segment.span(stream)
        if (qualifies(segment) && span.endSample > span.startSample) {
            events += VadSegmentEvent.End(span)
        } else {
            events += VadSegmentEvent.Discarded(span.id, span.startSample, span.endSample)
        }
        if (!keepPreroll) preroll.clear()
    }

    /**
     * Anchors this stream's sample clock when capture supplies an absolute position. A jump after audio has
     * already been accepted is a discontinuity (pause, dropped buffer); it must be handled by the caller, not
     * silently compressed into a shorter span.
     */
    private fun alignTo(startSample: Long) {
        require(startSample >= 0) { "startSample must not be negative" }
        if (!started) {
            nextSample = startSample
            pendingStartSample = startSample
        } else {
            require(startSample == nextSample) {
                "stream discontinuity: expected sample $nextSample, got $startSample"
            }
        }
    }

    private fun rememberPreroll(chunk: AudioChunk) {
        if (prerollChunks == 0) return
        preroll.addLast(chunk)
        while (preroll.size > prerollChunks) preroll.removeFirst()
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000

        /** 256 ms at 16 kHz, which is what Silero VAD consumes and OpenOats flushes. */
        const val CHUNK_SAMPLES = 4_096
        const val PREROLL_CHUNKS = 2
        const val MIN_SPEECH_SAMPLES = 16_000
        const val MAX_SEGMENT_SAMPLES = 12 * SAMPLE_RATE_HZ

        /** The recording settings' default: five seconds of silence before a segment ends. */
        const val DEFAULT_SILENCE_TIMEOUT_MS = 5_000

        /**
         * Stable across live and final passes and derived only from identity, never from cluster counts or
         * text. The final pass must not invent a new id when it re-decodes the same span (ADR-0004/0007).
         */
        fun spanId(sessionId: String, stream: Stream, startSample: Long): String =
            "$sessionId/${stream.name.lowercase()}/$startSample"
    }
}
