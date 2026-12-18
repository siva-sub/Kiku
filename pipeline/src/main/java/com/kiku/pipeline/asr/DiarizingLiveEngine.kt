package com.kiku.pipeline.asr

/**
 * A streaming ASR engine that owns its own VAD and emits completed, diarized lines.
 *
 * Implementations are not [StreamingAsrSlot]s: the engine's endpointing is authoritative, so the app feeds it
 * continuous PCM instead of cutting VAD spans first.
 */
interface DiarizingLiveEngine : AutoCloseable {
    fun prepare(onStatus: (String) -> Unit)

    fun start()

    /** Feed PCM; return every line that completed during this call. */
    fun accept(samples: FloatArray): List<DiarizedLiveSegment>

    /** Stop the stream and return any final lines. */
    fun finish(): List<DiarizedLiveSegment>

    /** Latest in-progress text, empty when nothing is open. */
    fun partialText(): String
}
