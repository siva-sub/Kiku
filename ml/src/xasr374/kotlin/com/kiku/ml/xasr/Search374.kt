package com.kiku.ml.xasr

/** Up to two independent CTC histories share the immutable scratch count tree and packet workspace. */
internal class Search374(private val pieces: ScratchPieces363, prior: ByteArray) : AutoCloseable {
    private var handle = create(prior.verified363(PRIOR))

    init {
        check(handle != 0L) { "Cannot initialize revision search" }
    }

    /** Open a new history. Keep the same history for the same voice across language changes. */
    @Synchronized
    fun start(): Line {
        check(handle != 0L)
        val id = begin(handle)
        check(id != 0L) { "Cannot start another scratch line" }
        return Line(id)
    }

    /** Single utterance. Each returned preview replaces the previous one in full. */
    inner class Line internal constructor(private var id: Long) : AutoCloseable {
        private val preview = WordPreview363()
        private var draining = false
        private var started = false
        private var winner: IntArray? = null

        /** Private replay diagnostic. No winner exists after an interrupted or failed flush. */
        fun finalIds(): IntArray = synchronized(this@Search374) { checkNotNull(winner).copyOf() }

        /** Resolve any old suffix, keep the invariant midpoint and display an expendable continuation. */
        fun push(scores: FloatArray): Preview363 = guarded {
            check(!draining)
            val result = advance(scores, 8, LIVE)
            val ids = result.copyOfRange(1, result.size)
            preview.update(pieces.decode(ids, ids.size, false), pieces.decode(ids, result[0], false))
        }

        /** Nonfinal packet in a real EOF flush. Do not show interim padding guesses. */
        fun drain(scores: FloatArray) = guarded {
            draining = true
            check(advance(scores, 8, INTERIOR).isEmpty())
        }

        /** Consume the last valid rows exactly once and release native state. */
        fun end(scores: FloatArray, count: Int): Preview363 = guarded {
            val result = advance(scores, count, LAST)
            val ids = result.copyOfRange(1, result.size)
            preview.finish(pieces.decode(ids, ids.size, true)).also {
                winner = ids
                close()
            }
        }

        /** No microphone samples were received. */
        fun empty(): Preview363 = guarded {
            check(!started)
            preview.finish("").also {
                winner = intArrayOf()
                close()
            }
        }

        override fun close() = synchronized(this@Search374) {
            if (handle != 0L && id != 0L) remove(handle, id)
            id = 0L
        }

        private fun advance(scores: FloatArray, count: Int, mode: Int): IntArray {
            require(scores.size == 12 * 12000 && count in 1..8)
            started = true
            return checkNotNull(packet(handle, id, scores, count, mode)) { "Invalid or oversized scratch stream" }
        }

        private inline fun <T> guarded(block: () -> T): T = synchronized(this@Search374) {
            check(handle != 0L && id != 0L)
            try {
                block()
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0L
    }

    private external fun create(prior: ByteArray): Long
    private external fun begin(ptr: Long): Long
    private external fun packet(ptr: Long, id: Long, scores: FloatArray, count: Int, mode: Int): IntArray?
    private external fun remove(ptr: Long, id: Long)
    private external fun destroy(ptr: Long)

    private companion object {
        const val PRIOR = "3dcc7915501643e072b5b1f4cca4fc53520f157a094b658183e5be78ea5765c5"
        const val LIVE = 0
        const val INTERIOR = 1
        const val LAST = 2

        init {
            System.loadLibrary("kiku_mobile374")
        }
    }
}
