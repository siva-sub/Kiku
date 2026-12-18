package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus

/**
 * A VAD model's lifecycle and per-chunk classification. The model is loaded before capture starts and closed
 * with the session's other native resources (ADR-0005); [VadSegmenter] owns the boundary logic, not the model.
 *
 * Implementations are single-threaded and must be fed exact [VadSegmenter.CHUNK_SAMPLES] chunks.
 */
interface VadSlot : VadChunkClassifier {

    val displayName: String

    fun status(): SlotStatus

    /** Load the model. A local model reports 1.0 on completion. */
    suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit)

    /** Clear model state between streams or sessions without releasing the loaded model. */
    fun reset()

    /** Release native resources. The slot may be prepared again. */
    fun close()
}
