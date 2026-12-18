package com.kiku.ml.xasr

/**
 * Opt-in live decoder, one instance per utterance and speaker. Consume full-vocabulary scores before
 * argmax on the owning inference thread. Width eight; at most 4096 acoustic steps, including EOF.
 * Keep the latest snapshot only. Persist exactly one line from [finish], never concatenate partials.
 */
internal class ScratchBeam363(private val pieces: ScratchPieces363, prior: ByteArray? = null) : AutoCloseable {
    private val preview = WordPreview363()
    private var handle = start(prior?.verified363("3dcc7915501643e072b5b1f4cca4fc53520f157a094b658183e5be78ea5765c5"))
    private var best = intArrayOf()
    private var finalized = false

    /** Diagnostic copy of the successful final winner, never a failed or partially flushed path. */
    val winner: IntArray get() {
        check(finalized)
        return best.copyOf()
    }

    init {
        check(handle != 0L) { "Cannot start scratch beam" }
    }

    /** One complete live packet, row-major. Raw logits and log probabilities differ only by row constants. */
    @Synchronized
    fun push(scores: FloatArray): Preview363 {
        check(handle != 0L)
        require(scores.size == PACKET)
        return guarded {
            val agreed = advance(scores, 0, scores.size)
            preview.update(pieces.decode(best, best.size, false), pieces.decode(best, agreed, false))
        }
    }

    /** Feed any residual and terminal rows in one operation. Padding must never produce visible partials. */
    @Synchronized
    fun finish(tail: FloatArray = floatArrayOf()): Preview363 {
        check(handle != 0L)
        require(tail.size % VOCAB == 0 && tail.size <= 25 * VOCAB)
        return try {
            for (offset in tail.indices step PACKET) advance(tail, offset, minOf(PACKET, tail.size - offset))
            preview.finish(pieces.decode(best, best.size, true)).also { finalized = true }
        } finally {
            close()
        }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) stop(handle)
        handle = 0L
    }

    private inline fun guarded(block: () -> Preview363): Preview363 = try {
        block()
    } catch (failure: Throwable) {
        // Native state may already have consumed part of this packet. Retrying would duplicate speech.
        close()
        throw failure
    }

    private fun advance(values: FloatArray, offset: Int, size: Int): Int {
        val snapshot = checkNotNull(step(handle, values, offset, size)) { "Invalid or oversized scratch stream" }
        best = snapshot.copyOfRange(1, snapshot.size)
        return snapshot[0]
    }

    private external fun start(prior: ByteArray?): Long
    private external fun step(handle: Long, scores: FloatArray, offset: Int, size: Int): IntArray?
    private external fun stop(handle: Long)

    private companion object {
        const val VOCAB = 12000
        const val PACKET = 8 * VOCAB

        init {
            System.loadLibrary("kiku_revision363")
        }
    }
}
