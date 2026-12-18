package com.kiku.pipeline.asr

/** A bounded read from the shared recording clock; [startSample] is never a wall-clock approximation. */
data class SampleRead(val startSample: Long, val sampleCount: Int)

/**
 * One stream's durable-tape cursor. Live decoding waits for complete VAD blocks; a terminal capture drains
 * its real tail without padding it or dropping the last syllable. Separate instances keep ME/THEM independent.
 * Only the single inference worker advances this object, after a successful read/decode.
 */
class CaptureReadCursor(private val blockSamples: Int = VadSegmenter.CHUNK_SAMPLES) {
    var offset: Long = 0
        private set

    init { require(blockSamples > 0) }

    fun next(availableSamples: Long, terminal: Boolean): SampleRead? {
        require(availableSamples >= offset) { "capture tape was truncated behind its decoder cursor" }
        val remaining = availableSamples - offset
        if (remaining == 0L || !terminal && remaining < blockSamples) return null
        return SampleRead(offset, minOf(remaining, blockSamples.toLong()).toInt())
    }

    fun advance(read: SampleRead) {
        require(read.startSample == offset && read.sampleCount in 1..blockSamples) {
            "capture cursor may advance only through its next contiguous block"
        }
        offset += read.sampleCount
    }
}
