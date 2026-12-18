package com.kiku.app.capture

import com.kiku.pipeline.audio.PcmTape

/**
 * Reads two aligned PCM tapes as interleaved frames for the AAC encoder: microphone on the left, the other
 * side on the right (the same rule as [com.kiku.pipeline.audio.Mixdown]). Chunked so a two-hour meeting is
 * never held in memory, and a stream that ended early is padded, never shifted.
 */
class PcmChunkReader(
    private val me: PcmTape,
    private val them: PcmTape?,
    val chunkFrames: Int = DEFAULT_CHUNK_FRAMES
) {

    val channels: Int = if (them != null) 2 else 1
    val totalFrames: Long = maxOf(me.sampleCount(), them?.sampleCount() ?: 0L)

    private var offsetSamples = 0L

    /** The next interleaved chunk, or null when both tapes are exhausted. */
    fun readChunk(): ShortArray? {
        if (offsetSamples >= totalFrames) return null
        val take = minOf(chunkFrames.toLong(), totalFrames - offsetSamples).toInt()
        val meChunk = me.read(offsetSamples, take)
        offsetSamples += take
        if (them == null) return meChunk
        val themChunk = them.read(offsetSamples - take, take)
        val out = ShortArray(take * 2)
        for (i in 0 until take) {
            out[i * 2] = meChunk.getOrElse(i) { 0 }
            out[i * 2 + 1] = themChunk.getOrElse(i) { 0 }
        }
        return out
    }

    private companion object {
        const val DEFAULT_CHUNK_FRAMES = 4_096
    }
}
