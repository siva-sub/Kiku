package com.kiku.pipeline.diarize

import com.kiku.pipeline.asr.AudioSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * An [AudioSource] view that refuses any single read above [maxReadSamples].
 *
 * The legacy diarizer materialised the whole remote stream; a long meeting is hundreds of megabytes of
 * float PCM and Android's Java heap cannot hold it. A hard ceiling turns "read only bounded windows" into a
 * checked contract instead of a convention.
 */
class BoundedAudioSource(
    private val delegate: AudioSource,
    val maxReadSamples: Int = MAX_READ_SAMPLES,
) : AudioSource {
    init {
        require(maxReadSamples > 0) { "maxReadSamples must be positive" }
    }

    override val sampleCount: Long get() = delegate.sampleCount

    override fun read(startSample: Long, count: Int): FloatArray {
        require(count in 1..maxReadSamples) {
            "diarization may read at most $maxReadSamples samples at a time, asked for $count"
        }
        require(startSample >= 0) { "startSample must not be negative" }
        return delegate.read(startSample, count)
    }

    /**
     * Read this source in bounded chunks, checking cancellation between chunks.
     *
     * [onChunk] receives the absolute start sample and exactly the requested number of samples; the loop never
     * asks for more than [chunkSamples], so a two-hour tape is processed one small array at a time.
     */
    suspend fun readChunks(
        chunkSamples: Int,
        onChunk: suspend (startSample: Long, samples: FloatArray) -> Unit,
    ) {
        require(chunkSamples in 1..maxReadSamples) {
            "chunkSamples must be in 1..$maxReadSamples"
        }
        var offset = 0L
        while (offset < sampleCount) {
            currentCoroutineContext().ensureActive()
            val count = minOf(chunkSamples.toLong(), sampleCount - offset).toInt()
            val samples = read(offset, count)
            require(samples.size == count) {
                "audio source returned ${samples.size} of $count samples at $offset before the end"
            }
            onChunk(offset, samples)
            offset += count
        }
    }

    companion object {
        /** Three seconds at 16 kHz: the pinned WeSpeaker LiteRT graph's declared 298-frame input. */
        const val MAX_READ_SAMPLES = 48_000
    }
}
