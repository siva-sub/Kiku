package com.kiku.app.controller

import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AudioSource

/**
 * Reads the audio behind one finished utterance by its timestamps (16 kHz, absolute session time).
 *
 * The old identification pass looked audio up by VAD-span id. That stopped working the moment the final pass
 * became sentence-based (ADR-0031): a sentence has its own id and its own times, so the map lookup returned
 * null and no voice was ever identified on the new path. Time is the one thing both passes share.
 */
internal object UtteranceAudio {

    const val SAMPLE_RATE_HZ = 16_000L

    /** The utterance's samples, or null when the times are empty or fall outside the recording. */
    fun samples(line: Utterance, source: AudioSource): FloatArray? {
        if (line.endMs <= line.startMs) return null
        val from = (line.startMs * SAMPLE_RATE_HZ / 1_000L).coerceIn(0, source.sampleCount)
        val until = (line.endMs * SAMPLE_RATE_HZ / 1_000L).coerceIn(from, source.sampleCount)
        val count = (until - from).toInt()
        if (count <= 0) return null
        val samples = source.read(from, count)
        return if (samples.isEmpty()) null else samples
    }
}
