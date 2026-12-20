package com.kiku.app.capture

/**
 * The capture format every stream and every consumer agrees on. 16 kHz mono is what both ASR runtimes want
 * (ADR-0004) and what every encoder accepts; 20 ms chunks keep latency below one frame of the recording dock
 * while leaving the AudioRecord read loop cheap.
 */
object CaptureAudio {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHUNK_SAMPLES = 320
    const val CHUNK_MS = 20
    const val BYTES_PER_SAMPLE = 2

    // Half a second of driver headroom for a busy reader. Requests stay at 20 ms.
    internal const val RECORD_RESERVE_SAMPLES = SAMPLE_RATE_HZ / 2

    internal fun recordBufferBytes(minimumBytes: Int): Int =
        maxOf(minimumBytes * 2, RECORD_RESERVE_SAMPLES * BYTES_PER_SAMPLE)
}
