package com.kiku.pipeline.asr

import com.kiku.core.Stream

/**
 * Random-access 16 kHz mono audio for one pass.
 *
 * The final pass re-reads the same VAD spans from the session tape instead of holding a two-hour meeting in
 * memory. [read] is allowed to return fewer samples only at the end of the source.
 */
interface AudioSource {
    val sampleCount: Long
    fun read(startSample: Long, count: Int): FloatArray
}

/** An in-memory source for tests and short imports. Capture uses a tape-backed implementation. */
class FloatArrayAudioSource(private val samples: FloatArray) : AudioSource {

    override val sampleCount: Long get() = samples.size.toLong()

    override fun read(startSample: Long, count: Int): FloatArray {
        if (count <= 0 || startSample >= samples.size) return FloatArray(0)
        val from = startSample.coerceAtLeast(0).toInt()
        val until = minOf(samples.size, from + count)
        return samples.copyOfRange(from, until)
    }
}

/** One captured stream and where its samples can be read. */
data class StreamAudio(val stream: Stream, val audio: AudioSource)
