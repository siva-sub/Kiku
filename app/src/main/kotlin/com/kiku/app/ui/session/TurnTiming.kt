package com.kiku.app.ui.session

import com.kiku.app.ui.formatClock
import com.kiku.core.Utterance

/** Inclusive start, exclusive end, always on the recording clock (never player speed). */
internal data class TurnRange(val start: Long, val end: Long) {
    init { require(start >= 0 && end > start) }
    val length get() = end - start

    fun edge(left: Boolean, time: Long, limit: Long): TurnRange {
        val gap = minOf(length, STEP)
        return if (left) copy(start = time.coerceIn(0, end - gap))
        else copy(end = time.coerceIn(start + gap, limit))
    }

    fun move(delta: Long, limit: Long): TurnRange {
        val clamped = delta.coerceIn(-start, limit - end)
        return TurnRange(start + clamped, end + clamped)
    }

    fun window(limit: Long): TurnRange {
        val size = (length + 6_000).coerceIn(10_000, limit.coerceAtLeast(10_000)).coerceAtMost(limit)
        val from = (start - (size - length) / 2).coerceIn(0, limit - size)
        return TurnRange(from, from + size)
    }

    fun preview(limit: Long) = TurnRange((start - 1000).coerceAtLeast(0), (end + 1000).coerceAtMost(limit))

    companion object {
        const val STEP = 100L

        fun at(cursor: Long, limit: Long): TurnRange {
            val length = minOf(limit, 3000L)
            val start = cursor.coerceIn(0, limit - length)
            return TurnRange(start, start + length)
        }
    }
}

internal data class TurnNeighbors(val previous: Utterance?, val overlaps: List<Utterance>, val next: Utterance?)

internal fun neighbors(lines: List<Utterance>, id: String?, range: TurnRange): TurnNeighbors {
    var before: Utterance? = null
    var after: Utterance? = null
    val overlap = mutableListOf<Utterance>()
    for (line in lines) {
        if (line.id == id || line.hiddenByUser || line.droppedReason != null) continue
        when {
            line.endMs <= range.start -> if (before == null || line.endMs > before.endMs) before = line
            line.startMs >= range.end -> if (after == null || line.startMs < after.startMs) after = line
            else -> overlap += line
        }
    }
    return TurnNeighbors(before, overlap, after)
}

internal fun preciseClock(timeMs: Long): String = formatClock(timeMs) + "." +
    (timeMs % 1000).toString().padStart(3, '0').trimEnd('0').ifEmpty { "0" }

/** Mark intersecting half-open spans, not merely adjacent words. One sweep after sorting. */
internal fun intersectingTurns(lines: List<Utterance>): Set<String> = buildSet {
    var longest: Utterance? = null
    for (line in lines.sortedBy { it.startMs }) {
        if (line.hiddenByUser || line.droppedReason != null || line.startMs >= line.endMs) continue
        val prior = longest
        if (prior != null && line.startMs < prior.endMs) {
            add(line.id)
            add(prior.id)
        }
        if (prior == null || line.endMs > prior.endMs) longest = line
    }
}
