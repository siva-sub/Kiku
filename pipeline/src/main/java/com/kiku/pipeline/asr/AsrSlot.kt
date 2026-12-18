package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus

/**
 * Per-request transcription options.
 *
 * The vocabulary is deliberately `RecognizerIntent`'s, because one supported backend **is** the platform's
 * own recogniser (ADR-0022): [biasingStrings] is `EXTRA_BIASING_STRINGS`, [wordTiming] is
 * `EXTRA_REQUEST_WORD_TIMING`, and so on. Modelled once here, honoured by whichever backend can.
 *
 * Backends must ignore what they cannot do rather than approximate it — [AsrSlot.capabilities] is how the UI
 * knows which controls to hide.
 */
data class AsrOptions(
    /** Participant names and glossary terms to bias towards. Empty means "no biasing". */
    val biasingStrings: List<String> = emptyList(),
    /** Ask for word-level timestamps. Only returned if the backend supports it; never fabricated. */
    val wordTiming: Boolean = false,
    /** Ask for per-word confidence. */
    val wordConfidence: Boolean = false,
    /** BCP-47 tag, or null for the backend's default / auto-detection. */
    val language: String? = null,
    /** Let the backend detect and/or switch language. */
    val languageDetection: Boolean = false,
    /** Mask profanity. Platform recognisers default this to true; a transcript must not (ADR-0018). */
    val maskOffensiveWords: Boolean = false
) {
    companion object {
        /**
         * What a meeting transcript asks for by default: names biased, profanity untouched, no language
         * forcing. Backends that cannot bias simply never see a difference.
         */
        val FOR_MEETING = AsrOptions(maskOffensiveWords = false)
    }
}

/** What this backend can honour. Mirrors the relevant `RecognizerIntent` extras. */
data class AsrCapabilities(
    val streaming: Boolean = false,
    val wordTiming: Boolean = false,
    val wordConfidence: Boolean = false,
    val biasingStrings: Boolean = false,
    val languageDetection: Boolean = false
)

/** One transcribed segment with whatever timing the backend could actually provide. */
data class AsrSegment(
    val text: String,
    /** Absolute times in the session's own timeline; null when the backend gave none. */
    val startMs: Long? = null,
    val endMs: Long? = null,
    /** Word-level times, present only when [AsrOptions.wordTiming] was honoured. */
    val words: List<AsrWord> = emptyList()
)

data class AsrWord(val text: String, val startMs: Long, val endMs: Long, val confidence: Double? = null)

/**
 * The transcription slot contract, shaped after OpenOats' `TranscriptionBackend` and narrowed to what a
 * phone needs (ADR-0004, ADR-0005).
 *
 * One implementation per runtime: sherpa-onnx streaming (live), sherpa-onnx offline or LiteRT (final).
 * Implementations are `@UncheckedSendable` equivalents — written once in [prepare] before any [transcribe]
 * call, never mutated afterwards.
 */
interface AsrSlot {

    /** Human-readable name for the picker, e.g. "Nemotron 3.5 ASR Streaming 0.6B int8". */
    val displayName: String

    /** What this backend can honour from [AsrOptions]; the UI hides everything else. */
    val capabilities: AsrCapabilities

    fun status(): SlotStatus

    /**
     * Load the model. At most one prepare is live at a time, and it must complete before any [transcribe];
     * after [close] the slot may be prepared again (the two-model choreography in ADR-0005 relies on this).
     * [onProgress] reports download fraction 0..1; loading a local model reports 1.0 at the end.
     */
    suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit)

    /**
     * Transcribe one VAD segment of 16 kHz mono float samples.
     *
     * [previousContext] is the trailing words of the prior segment, used to prime the decoder for
     * cross-segment continuity. Backends that cannot prompt ignore it.
     *
     * Returns empty text when no speech was found — never null, so callers do not branch on absence.
     */
    suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions = AsrOptions.FOR_MEETING
    ): String

    /** Release native resources. The slot may be re-prepared afterwards. */
    fun close()
}

/**
 * A streaming recogniser: same model, but audio is pushed and text arrives incrementally (ADR-0004's live
 * pass). Kept separate from [AsrSlot] because a batch backend cannot be adapted to it — the streaming models
 * are cache-aware and compute only new frames, which a chunked batch model cannot emulate.
 */
interface StreamingAsrSlot : AsrSlot {
    /** Begin a stream. Called once per session. */
    fun startStream()

    /** Push samples; returns the current partial hypothesis for the open segment. */
    suspend fun accept(samples: FloatArray): String

    /** True when the model's own endpointing says the segment is finished. */
    fun isEndpoint(): Boolean

    /** Finish the open segment and return its final text. */
    suspend fun finishSegment(): String

    /** Optional onsets of the immediately preceding final; not word intervals. Cleared on reset. */
    fun finalPieces(): RecognitionPieces? = null

    /** Abandon the open segment without emitting text (reader cancelled). */
    fun resetStream()

    /**
     * A decoder state over the same loaded model, for the other captured stream. Cheap adapters return
     * themselves; a cache-aware adapter must return an instance with its own caches (the two streams interleave).
     */
    fun fork(): StreamingAsrSlot = this
}
