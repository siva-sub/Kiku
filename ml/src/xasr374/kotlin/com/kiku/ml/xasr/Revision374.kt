package com.kiku.ml.xasr

import java.io.File

/**
 * Opt-in 16 kHz scratch reader. Two caller-assigned lines can share weights; it does not separate a mix.
 * Work runs synchronously on the caller's inference thread, never on an audio callback or the UI thread.
 */
internal class Revision374 private constructor(private val net: Packet374, private val search: Search374) : AutoCloseable {
    private val active = mutableSetOf<Voice>()
    private val scores = FloatArray(12 * 12000)
    private var closed = false

    /** Open a history for one stream, not one per pause, language change or input buffer. */
    @Synchronized
    fun start(): Voice {
        check(!closed && active.size < 2)
        return Voice(search.start()).also { active.add(it) }
    }

    /** A single open transcript. Cancel with [close] or persist just the result of [finish]. */
    inner class Voice internal constructor(private val line: Search374.Line) : AutoCloseable {
        private val bank = ScratchFbank143()
        private val state = Packet374.Cache()
        private val frames = FloatArray(32 * 80)
        private var pending = 0
        private var samples = 0
        private var steps = 0

        /** Each preview replaces the entire open line, even when the provisional word gets shorter. */
        fun push(pcm: FloatArray): List<Preview363> = synchronized(this@Revision374) {
            check(this in active)
            val end = samples.toLong() + pcm.size
            require(((end + 80) / 160 + 69) / 4 <= 4096 && pcm.all(Float::isFinite))
            val updates = mutableListOf<Preview363>()
            try {
                var at = 0
                while (at < pcm.size) {
                    val next = minOf(pcm.size, at + 4096)
                    accept(bank.push(pcm.copyOfRange(at, next))) { updates.add(line.push(scores)) }
                    at = next
                }
                samples = end.toInt()
                check(steps == maxOf(0, (samples - 120) / 5120) * 8)
                updates
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        /** Flush once. The first terminal packet can repair the last live draft, even at an exact packet edge. */
        fun finish(): Preview363 = synchronized(this@Revision374) {
            check(this in active)
            try {
                if (samples == 0) return@synchronized line.empty()
                val total = ((samples + 80) / 160 + 69) / 4
                check(total - steps in 17..25)
                var final: Preview363? = null
                fun terminal(count: Int) {
                    check(steps <= total && final == null)
                    if (steps == total) final = line.end(scores, count) else line.drain(scores)
                }
                accept(bank.push(FloatArray(10560)), ::terminal)
                accept(bank.finish(), ::terminal)
                if (pending > 0) terminal(infer())
                check(steps == total)
                checkNotNull(final)
            } finally {
                close()
            }
        }

        override fun close() = synchronized(this@Revision374) {
            if (active.remove(this)) {
                line.close()
                bank.reset()
                frames.fill(0f)
                state.clear()
            }
        }

        private inline fun accept(rows: Array<FloatArray>, emit: (Int) -> Unit) {
            for (row in rows) {
                check(row.size == 80 && row.all(Float::isFinite))
                row.copyInto(frames, pending * 80)
                pending++
                if (pending == 32) emit(infer())
            }
        }

        private fun infer(): Int {
            net.infer(state, frames, pending, scores)
            val count = (pending + 3) / 4
            pending = 0
            steps += count
            return count
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        active.toList().forEach { it.close() }
        scores.fill(0f)
        search.close()
        net.close()
    }

    companion object {
        /** The graph, scratch vocabulary and training-only prior must be supplied out of band. */
        fun open(graph: File, table: ByteArray, prior: ByteArray): Revision374 {
            val search = Search374(ScratchPieces363(table), prior)
            return try {
                Revision374(Packet374.open(graph), search)
            } catch (failure: Throwable) {
                search.close()
                throw failure
            }
        }
    }
}
