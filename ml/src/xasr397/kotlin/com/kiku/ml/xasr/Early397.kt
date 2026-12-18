package com.kiku.ml.xasr

import java.io.File

/** Snapshot for one line. The clock is end-exclusive mono samples, not wall time. */
internal data class Tick397(val samples: Int, val value: Preview363, val diagnostics: List<Double> = emptyList()) {
    val early: Boolean get() = diagnostics.isNotEmpty()
}

internal enum class Mode397 { OFF, ALL, SELECT }

/**
 * Experimental reader with an extra display opportunity, never an extra commit. Call on one bounded
 * inference worker, not the microphone or UI thread. The two lines need separate caller-supplied audio.
 */
internal class Early397 private constructor(private val net: Packet374, private val search: Tail397) : AutoCloseable {
    private val active = mutableSetOf<Voice>()
    private val scores = FloatArray(12 * 12000)
    private var closed = false

    /** A decision rule only sees fixed-size spelling and score features. The default skips partial inference. */
    @Synchronized fun start(mode: Mode397 = Mode397.OFF, rule: DoubleArray? = null): Voice {
        check(!closed && active.size < 2)
        require((mode == Mode397.SELECT) == (rule != null))
        val weights = rule?.copyOf()?.also { require(it.size == 32 && it.all(Double::isFinite)) }
        return Voice(search.start(), mode, weights).also { active.add(it) }
    }

    inner class Voice internal constructor(
        private val line: Tail397.Line,
        private val mode: Mode397,
        private val weights: DoubleArray?,
    ) : AutoCloseable {
        private val bank = ScratchFbank143()
        private val cache = Packet374.Cache()
        private val frames = FloatArray(32 * 80)
        private var pending = 0
        private var samples = 0
        private var steps = 0
        var opportunities = 0
            private set
        var calls = 0
            private set

        /** Replace this line in full for each snapshot. Persist none of the partial results. */
        fun push(pcm: FloatArray): List<Tick397> = synchronized(this@Early397) {
            check(this in active)
            val end = samples.toLong() + pcm.size
            require(((end + 80) / 160 + 69) / 4 <= 4096 && pcm.all(Float::isFinite))
            val events = mutableListOf<Tick397>()
            try {
                var at = 0
                while (at < pcm.size) {
                    val next = minOf(at + 4096, pcm.size)
                    for (row in bank.push(pcm.copyOfRange(at, next))) {
                        append(row)
                        if (pending == 16 && steps > 0) {
                            opportunities++
                            if (mode != Mode397.OFF && line.canRevise()) preview()?.let(events::add)
                        } else if (pending == 32) {
                            infer()
                            events.add(Tick397(120 + 640 * steps, line.full(scores)))
                        }
                    }
                    at = next
                }
                samples = end.toInt()
                check(steps == maxOf(0, (samples - 120) / 5120) * 8)
                check(opportunities == maxOf(0, (samples - 2680) / 5120))
                events
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        private fun preview(): Tick397? {
            // Packet374 writes its cache only on a 32-row call. The next 16 real rows replace the padded tail.
            net.infer(cache, frames, 16, scores)
            calls++
            val proposal = line.half(scores) { x ->
                weights == null || x.indices.sumOf { weights[it] * x[it] } >= 0.0
            } ?: return null
            return Tick397(2680 + steps * 640, proposal.preview, proposal.features.toList())
        }

        /** Only a true endpoint flushes the reader. The tail can revise but cannot open an early call. */
        fun finish(): Tick397 = synchronized(this@Early397) {
            check(this in active)
            try {
                if (samples == 0) return@synchronized Tick397(0, line.empty())
                val total = ((samples + 80) / 160 + 69) / 4
                check(total - steps in 17..25)
                var final: Preview363? = null
                fun terminal() {
                    val count = infer()
                    check(steps <= total && final == null)
                    if (steps == total) final = line.end(scores, count) else line.drain(scores)
                }
                for (row in bank.push(FloatArray(10560)) + bank.finish()) {
                    append(row)
                    if (pending == 32) terminal()
                }
                if (pending > 0) terminal()
                check(steps == total)
                Tick397(samples, checkNotNull(final))
            } finally {
                close()
            }
        }

        fun finalIds(): IntArray = line.finalIds()

        private fun append(row: FloatArray) {
            check(row.size == 80 && row.all(Float::isFinite))
            row.copyInto(frames, pending * 80)
            pending++
        }

        private fun infer(): Int {
            net.infer(cache, frames, pending, scores)
            val count = (pending + 3) / 4
            steps += count
            pending = 0
            return count
        }

        override fun close() = synchronized(this@Early397) {
            if (active.remove(this)) {
                line.close()
                bank.reset()
                cache.clear()
                frames.fill(0f)
            }
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        active.toList().forEach { it.close() }
        search.close()
        scores.fill(0f)
        net.close()
    }

    companion object {
        fun open(graph: File, table: ByteArray, prior: ByteArray): Early397 {
            val search = Tail397(ScratchPieces363(table), prior)
            return try {
                Early397(Packet374.open(graph), search)
            } catch (failure: Throwable) {
                search.close()
                throw failure
            }
        }
    }
}
