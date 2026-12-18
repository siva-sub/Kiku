package com.kiku.pipeline.diarize

/**
 * The bounded sample window a diarization turn is embedded from.
 *
 * The pinned WeSpeaker LiteRT graph declares a fixed 298-frame fbank input (about 3 s at 16 kHz with a 10 ms
 * shift) and crops longer sequences. Reading an entire multi-minute turn therefore adds no model input while
 * allocating unbounded PCM; the first [MAX_SAMPLES] is exactly the graph's declared window.
 */
object TurnEmbeddingWindow {
    /** 3 s at 16 kHz: the model's 298 fbank frames start inside these samples. */
    const val MAX_SAMPLES = 48_000

    /** One 25 ms fbank frame at 16 kHz. Shorter turns have no features to embed. */
    const val MIN_SAMPLES = 400

    /** [startSample] until the window's end, or null when the turn is too short to embed. */
    fun forTurn(startSample: Long, endSample: Long): LongRange? {
        require(startSample >= 0) { "startSample must not be negative" }
        require(endSample >= startSample) { "endSample must not precede startSample" }
        val length = endSample - startSample
        if (length < MIN_SAMPLES) return null
        return startSample until startSample + minOf(length, MAX_SAMPLES.toLong())
    }
}
