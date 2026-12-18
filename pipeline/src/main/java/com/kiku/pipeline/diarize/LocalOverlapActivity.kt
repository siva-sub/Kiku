package com.kiku.pipeline.diarize

import com.kiku.core.SpeakerLabel

/** Durable evidence of simultaneous activity, never a mapping from window slots to people. */
object LocalOverlapActivity {
    private data class Edge(val atMs: Long, val local: Int, val delta: Int)

    /** Half-open runs are intersected before global clustering or minimum embedding length can erase overlap. */
    fun spans(turns: List<LocalSpeakerTurn>): List<SpeakerSpan> {
        val edges = turns.flatMap { turn ->
            require(turn.localSpeaker in 0..2 && turn.startMs >= 0 && turn.endMs >= turn.startMs)
            if (turn.startMs == turn.endMs) emptyList()
            else listOf(Edge(turn.startMs, turn.localSpeaker, 1), Edge(turn.endMs, turn.localSpeaker, -1))
        }.sortedBy { it.atMs }
        val active = IntArray(3)
        val result = mutableListOf<SpeakerSpan>()
        var openAt: Long? = null
        var i = 0
        while (i < edges.size) {
            val time = edges[i].atMs
            do {
                val edge = edges[i++]
                active[edge.local] += edge.delta
            } while (i < edges.size && edges[i].atMs == time)
            check(active.all { it >= 0 })
            val hasOverlap = active.count { it > 0 } > 1
            if (hasOverlap) {
                if (openAt == null) openAt = time
            } else {
                openAt?.let { result += SpeakerSpan(it, time, SpeakerLabel.Overlap) }
                openAt = null
            }
        }
        check(openAt == null && active.all { it == 0 })
        return result
    }

    /** Choose the longest locally single-speaker interval for embedding (earliest on a tie). */
    fun exclusive(startMs: Long, endMs: Long, overlap: List<SpeakerSpan>): LongRange {
        require(startMs >= 0 && endMs >= startMs)
        // `spans` emits disjoint, time-ordered overlap, so the first relevant end is searchable.
        var low = 0
        var high = overlap.size
        while (low < high) {
            val mid = low + (high - low) / 2
            if (overlap[mid].endMs <= startMs) low = mid + 1 else high = mid
        }
        var cursor = startMs
        var best = startMs until startMs
        fun consider(end: Long) {
            if (end - cursor > best.last + 1 - best.first) best = cursor until end
        }
        for (i in low until overlap.size) {
            val other = overlap[i]
            if (other.startMs >= endMs) break
            consider(other.startMs)
            cursor = maxOf(cursor, other.endMs)
            if (cursor >= endMs) return best
        }
        consider(endMs)
        return best
    }
}
