package com.kiku.pipeline.diarize

import kotlin.math.abs

/** Exact recording-local sample-clock scoring. Unlike the legacy bake-off, concurrent voices are retained. */
object OverlapDiarizationScore {
    data class Turn(val speaker: String?, val start: Long, val end: Long)

    data class Counts(val hits: Long, val misses: Long, val falseAlarms: Long) {
        val precision: Double? get() = if (hits + falseAlarms == 0L) null else hits.toDouble() / (hits + falseAlarms)
        val recall: Double? get() = if (hits + misses == 0L) null else hits.toDouble() / (hits + misses)
    }

    data class Report(
        val referenceSpeakerSamples: Long,
        val missedSpeakerSamples: Long,
        val falseSpeakerSamples: Long,
        val confusedSpeakerSamples: Long,
        val scoredSamples: Long,
        val vad: Counts,
        val overlap: Counts,
        val withinSpeechBoundaries: Counts,
        val speakerMapping: Map<String, String>,
        /** Per-reference-speaker intersection over union, paired by maximum total Jaccard. */
        val jer: Double?
    ) {
        val der: Double? get() = if (referenceSpeakerSamples == 0L) null else
            (missedSpeakerSamples + falseSpeakerSamples + confusedSpeakerSamples).toDouble() / referenceSpeakerSamples
    }

    private data class Interval(val start: Long, val end: Long, val ref: Set<String?>, val pred: Set<String?>) {
        val samples: Long get() = end - start
    }

    /** A null predicted speaker means speech without stable attribution, not silence or a matchable label. */
    fun score(
        reference: List<Turn>, predicted: List<Turn>, recordingSamples: Long,
        boundaryToleranceSamples: Long, includeOverlap: Boolean = true
    ): Report {
        require(recordingSamples in 1..Long.MAX_VALUE / 1_000_000 && boundaryToleranceSamples in 0..recordingSamples)
        require(reference.none { it.speaker == null }) { "A reference speaker must have an identity within this recording" }
        require((reference + predicted).all {
            it.start >= 0 && it.start < it.end && it.end <= recordingSamples && it.speaker?.isNotBlank() != false
        }) { "Invalid half-open turns on the locked sample clock" }
        val r = reference.mapNotNull { it.speaker }.distinct().sorted()
        val p = predicted.mapNotNull { it.speaker }.distinct().sorted()
        require(r.size <= 256 && p.size <= 256) { "Unbounded speaker label inventory" }
        val all = intervals(reference, predicted, recordingSamples)
        val selected = all.filter { includeOverlap || it.ref.size <= 1 }
        val shared = Array(r.size) { LongArray(p.size) }
        val rSamples = LongArray(r.size)
        val pSamples = LongArray(p.size)
        val rr = r.withIndex().associate { (i, s) -> s to i }
        val pp = p.withIndex().associate { (i, s) -> s to i }
        for (i in selected) {
            val ri = i.ref.mapNotNull { it?.let(rr::get) }
            val pi = i.pred.mapNotNull { it?.let(pp::get) }
            for (a in ri) rSamples[a] += i.samples
            for (b in pi) pSamples[b] += i.samples
            for (a in ri) for (b in pi) shared[a][b] += i.samples
        }
        val n = maxOf(r.size, p.size)
        val derMap = maxAssignment(Array(n) { a -> DoubleArray(n) { b -> shared.getOrNull(a)?.getOrNull(b)?.toDouble() ?: 0.0 } })
        val labelMap = r.indices.filter { derMap[it] < p.size && shared[it][derMap[it]] > 0 }.associate { p[derMap[it]] to r[it] }
        var refTotal = 0L
        var misses = 0L
        var falseSpeaker = 0L
        var confused = 0L
        for (i in selected) {
            val k = i.ref.size
            val m = i.pred.size
            val correct = i.pred.count { s -> s != null && labelMap[s]?.let(i.ref::contains) == true }
            refTotal += k * i.samples
            misses += (k - m).coerceAtLeast(0) * i.samples
            falseSpeaker += (m - k).coerceAtLeast(0) * i.samples
            confused += (minOf(k, m) - correct) * i.samples
        }
        val jaccard = Array(n) { a -> DoubleArray(n) { b ->
            if (a >= r.size || b >= p.size || shared[a][b] == 0L) 0.0 else
                shared[a][b].toDouble() / (rSamples[a] + pSamples[b] - shared[a][b])
        } }
        val jerMap = maxAssignment(jaccard)
        val activeRefs = r.indices.filter { rSamples[it] > 0 }
        val jer = activeRefs.takeIf { it.isNotEmpty() }?.let { indices ->
            indices.sumOf { a -> 1.0 - jaccard[a][jerMap[a]] } / indices.size
        }
        return Report(refTotal, misses, falseSpeaker, confused, selected.sumOf { it.samples },
            activity(all, 1), activity(all, 2), boundaryCounts(all, boundaryToleranceSamples), labelMap, jer)
    }

    private fun intervals(ref: List<Turn>, pred: List<Turn>, end: Long): List<Interval> {
        data class Event(val track: Int, val label: String?, val delta: Int)
        val events = sortedMapOf<Long, MutableList<Event>>(0L to mutableListOf(), end to mutableListOf())
        for ((track, turns) in listOf(ref, pred).withIndex()) for (t in turns) {
            events.getOrPut(t.start) { mutableListOf() }.add(Event(track, t.speaker, 1))
            events.getOrPut(t.end) { mutableListOf() }.add(Event(track, t.speaker, -1))
        }
        val active = List(2) { mutableMapOf<String?, Int>() }
        val out = mutableListOf<Interval>()
        var start = 0L
        for ((at, changes) in events) {
            if (at > start) out += Interval(start, at, active[0].keys.toSet(), active[1].keys.toSet())
            for ((track, label, delta) in changes) {
                val m = active[track]
                val k = (m[label] ?: 0) + delta
                if (k == 0) m.remove(label) else m[label] = k
            }
            start = at
        }
        return out
    }

    private fun activity(rows: List<Interval>, count: Int): Counts {
        var h = 0L
        var m = 0L
        var f = 0L
        for (i in rows) {
            val r = i.ref.size >= count
            val p = i.pred.size >= count
            if (r && p) h += i.samples
            if (r && !p) m += i.samples
            if (p && !r) f += i.samples
        }
        return Counts(h, m, f)
    }

    private fun boundaryCounts(rows: List<Interval>, tolerance: Long): Counts {
        fun changes(lab: (Interval) -> Set<String?>): List<Long> = rows.zipWithNext().mapNotNull { (a, b) ->
            b.start.takeIf { lab(a).isNotEmpty() && lab(b).isNotEmpty() && lab(a) != lab(b) }
        }
        val r = changes { it.ref }; val p = changes { it.pred }
        var i = 0; var j = 0; var hit = 0L
        while (i < r.size && j < p.size) {
            val d = r[i] - p[j]
            when {
                abs(d) <= tolerance -> { i++; j++; hit++ }
                d < 0L -> i++
                else -> j++
            }
        }
        return Counts(hit, r.size - hit, p.size - hit)
    }

    /** Minimum-cost Hungarian assignment on negated scores; padded rows and columns are zero-weight. */
    private fun maxAssignment(weight: Array<DoubleArray>): IntArray {
        val n = weight.size
        val u = DoubleArray(n + 1); val v = DoubleArray(n + 1)
        val p = IntArray(n + 1); val way = IntArray(n + 1)
        for (i in 1..n) {
            p[0] = i
            val min = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
            val used = BooleanArray(n + 1)
            var j0 = 0
            do {
                used[j0] = true
                val row = p[j0]
                var delta = Double.POSITIVE_INFINITY
                var j1 = 0
                for (j in 1..n) if (!used[j]) {
                    val cur = -weight[row - 1][j - 1] - u[row] - v[j]
                    if (cur < min[j]) { min[j] = cur; way[j] = j0 }
                    if (min[j] < delta) { delta = min[j]; j1 = j }
                }
                for (j in 0..n) {
                    if (used[j]) { u[p[j]] += delta; v[j] -= delta } else min[j] -= delta
                }
                j0 = j1
            } while (p[j0] != 0)
            do {
                val k = way[j0]
                p[j0] = p[k]
                j0 = k
            } while (j0 != 0)
        }
        val out = IntArray(n)
        for (j in 1..n) out[p[j] - 1] = j - 1
        return out
    }
}
