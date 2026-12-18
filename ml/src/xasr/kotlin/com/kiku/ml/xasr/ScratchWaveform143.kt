package com.kiku.ml.xasr

import java.io.File

/** Diagnostic path from normalized mono 16 kHz PCM to CTC IDs, without VAD or catalogue routing. */
internal class ScratchWaveform143 private constructor(
    private val frontend: ScratchFbank143,
    private val acoustic: ScratchAcousticStep142,
) : AutoCloseable {
    private var finished = false
    private var closed = false

    @Synchronized
    fun push(samples: FloatArray): IntArray {
        check(!closed && !finished) { "Reset or reopen PCM stream before pushing samples" }
        require(samples.all(Float::isFinite)) { "Expected finite normalized mono PCM" }
        if (samples.isEmpty()) return intArrayOf()
        val emitted = ArrayList<Int>()
        // A caller's long delivery is not the persistent sample buffer or graph batch size.
        var i = 0
        while (i < samples.size) {
            val count = minOf(INPUT_CHUNK_LIMIT, samples.size - i)
            val b = if (count == samples.size) samples else samples.copyOfRange(i, i + count)
            emitted.addAll(acoustic.push(flatten(frontend.push(b))).toList())
            i += count
        }
        return emitted.toIntArray()
    }

    /** First complete reflected FBANK rows, then flush the terminal partial acoustic block. */
    @Synchronized
    fun finish(): IntArray {
        check(!closed) { "PCM stream is closed" }
        if (finished) return intArrayOf()
        val tail = acoustic.push(flatten(frontend.finish()))
        val flush = acoustic.finish()
        finished = true
        return tail + flush
    }

    @Synchronized
    fun reset() {
        check(!closed) { "PCM stream is closed" }
        frontend.reset()
        acoustic.reset()
        finished = false
    }

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            acoustic.close()
        }
    }

    private fun flatten(frames: Array<FloatArray>): FloatArray = FloatArray(frames.size * 80).also { out ->
        frames.forEachIndexed { i, row ->
            check(row.size == 80) { "Changed scratch FBANK dimension" }
            row.copyInto(out, i * 80)
        }
    }

    companion object {
        private const val INPUT_CHUNK_LIMIT = 4096

        fun open(file: File, bytes: Long, sha256: String, vocab: Int,
                 observeRawFrame: ((id: Int, topTwoMargin: Float) -> Unit)? = null): ScratchWaveform143 =
            ScratchWaveform143(ScratchFbank143(), ScratchAcousticStep142.open(file, bytes, sha256, vocab, observeRawFrame))
    }
}
