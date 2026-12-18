package com.kiku.ml.xasr

/** Locate the open unit using exactly the same delimiter table as the ordinary proof. */
internal fun start397(line: String): Int? {
    if (line.isEmpty()) return null
    val end = line.codePointBefore(line.length)
    val mark = Character.getType(end) in 6..8
    if (!Character.isLetterOrDigit(end) && !mark && end != 0x3007) return null
    val offset = WordPreview363().update(line, line).stable.length
    if (offset == 0 && WordPreview363().update(".$line", ".$line").stable.isEmpty()) return 0
    val next = offset + Character.charCount(line.codePointAt(offset))
    return if (next == line.length) offset else next
}

/** Only substitute inside the last unit. Extensions, truncations and changes across separators wait. */
internal fun open397(old: String, offer: String): Int? {
    if (offer.startsWith(old) || old.startsWith(offer)) return null
    val at = start397(old) ?: return null
    if (start397(offer) != at || !old.regionMatches(0, offer, 0, at)) return null
    if (Character.isIdeographic(old.codePointAt(at)) != Character.isIdeographic(offer.codePointAt(at))) return null
    return at
}

internal data class Offer397(val preview: Preview363, val features: DoubleArray)

/** One native workspace shared serially by two lines, each with a separate saved search and prefix proof. */
internal class Tail397(private val pieces: ScratchPieces363, prior: ByteArray) : AutoCloseable {
    private var handle = create(prior.verified363(PRIOR)).also { check(it != 0L) }

    @Synchronized
    fun start(): Line {
        check(handle != 0L)
        return Line(begin(handle).also { check(it != 0L) })
    }

    inner class Line internal constructor(private var id: Long) : AutoCloseable {
        private val words = WordPreview363()
        private var seen = 0
        private var agreed = ""
        private var last: Preview363? = null
        private var past = doubleArrayOf()
        private var used = false
        private var draining = false
        private var winner: IntArray? = null

        fun canRevise(): Boolean = !used && !draining && last?.let { start397(it.text) != null } == true

        fun full(scores: FloatArray): Preview363 = guard {
            check(!draining)
            val packet = checkNotNull(packet(handle, id, scores, 8, 0))
            val ids = packet.copyOfRange(1, packet.size)
            agreed = pieces.decode(ids, packet[0], false)
            val full = words.update(pieces.decode(ids, ids.size, false), agreed).copy(revision = ++seen)
            used = false
            last = full
            past = confidence(scores, 8)
            full
        }

        /** An offer is disposable. Even a shown offer never participates in the next proof. */
        fun half(scores: FloatArray, show: (DoubleArray) -> Boolean = { true }): Offer397? = guard {
            check(!draining && !used)
            val previous = checkNotNull(last)
            used = true
            val packet = checkNotNull(propose(handle, id, scores))
            val ids = packet.copyOfRange(1, packet.size)
            val text = pieces.decode(ids, ids.size, false)
            check(text.startsWith(agreed) && text.startsWith(previous.stable))
            val old = previous.text
            val start = open397(old, text) ?: return@guard null
            val same = old.commonPrefixWith(text).length
            val shape = doubleArrayOf(1.0, old.codePointCount(start, old.length).toDouble(),
                text.codePointCount(start, text.length).toDouble(), old.codePointCount(start, same).toDouble(),
                if (start == 0) 1.0 else 0.0, if (old[start].code < 128) 1.0 else 0.0,
                if (text[start].code < 128) 1.0 else 0.0, (old.length - agreed.length).toDouble())
            val features = shape + past + confidence(scores, 0)
            if (!show(features)) return@guard null
            val value = previous.copy(revision = ++seen, draft = text.substring(previous.stable.length))
            Offer397(value, features)
        }

        fun drain(scores: FloatArray) = guard {
            draining = true
            check(checkNotNull(packet(handle, id, scores, 8, 1)).isEmpty())
        }

        fun end(scores: FloatArray, count: Int): Preview363 = guard {
            val packet = checkNotNull(packet(handle, id, scores, count, 2))
            finish(packet.copyOfRange(1, packet.size))
        }

        fun empty(): Preview363 = guard {
            check(!draining && seen == 0)
            finish(intArrayOf())
        }

        fun finalIds(): IntArray = synchronized(this@Tail397) { checkNotNull(winner).copyOf() }

        private fun finish(ids: IntArray): Preview363 {
            val result = words.finish(pieces.decode(ids, ids.size, true)).copy(revision = ++seen)
            winner = ids
            close()
            return result
        }

        override fun close() = synchronized(this@Tail397) {
            if (handle != 0L && id != 0L) remove(handle, id)
            id = 0L
            last = null
            past.fill(0.0)
        }

        private inline fun <T> guard(block: () -> T): T = synchronized(this@Tail397) {
            check(handle != 0L && id != 0L)
            try {
                block()
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }
    }

    @Synchronized override fun close() {
        if (handle != 0L) destroy(handle)
        handle = 0L
    }

    private external fun create(prior: ByteArray): Long
    private external fun begin(ptr: Long): Long
    private external fun packet(ptr: Long, id: Long, scores: FloatArray, count: Int, mode: Int): IntArray?
    private external fun propose(ptr: Long, id: Long, scores: FloatArray): IntArray?
    private external fun remove(ptr: Long, id: Long)
    private external fun destroy(ptr: Long)

    private companion object {
        const val PRIOR = "3dcc7915501643e072b5b1f4cca4fc53520f157a094b658183e5be78ea5765c5"

        init { System.loadLibrary("kiku_early397") }

        // Four old rows before/after the extra 160 ms. Never inspect a following full-packet score.
        fun confidence(scores: FloatArray, first: Int): DoubleArray {
            val out = DoubleArray(12)
            repeat(4) { row ->
                val i = (row + first) * 12000
                var best = Float.NEGATIVE_INFINITY
                var second = best
                for (j in i + 1 until i + 12000) {
                    val v = scores[j]
                    if (v > best) {
                        second = best
                        best = v
                    } else if (v > second) second = v
                }
                out[row] = (best - scores[i]).toDouble().coerceIn(-16.0, 16.0)
                out[4 + row] = (best - second).toDouble().coerceAtMost(16.0)
                out[8 + row] = best.toDouble().coerceAtLeast(-16.0)
            }
            return out
        }
    }
}
