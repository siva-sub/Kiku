package com.kiku.pipeline.diarize

import java.math.BigInteger

/** Recording-local, zero-collar, overlap-inclusive metrics on a shared sample clock. */
object OverlapDiarizationScore152 {
    data class Span(val start: Long, val end: Long)

    /** A null hypothesis speaker is one detected but non-matchable lane, not silence. */
    data class Turn(val speaker: String?, val start: Long, val end: Long)

    data class Counts(val hits: Long, val misses: Long, val falseAlarms: Long) {
        val precision: Double? get() = rate(hits, hits + falseAlarms)
        val recall: Double? get() = rate(hits, hits + misses)
    }

    data class Report(
        val scoredSamples: Long,
        val referenceSpeakerSamples: Long,
        val missedSpeakerSamples: Long,
        val falseSpeakerSamples: Long,
        val confusedSpeakerSamples: Long,
        val unknownSpeakerSamples: Long,
        val vad: Counts,
        val overlap: Counts,
        /** Hypothesis to reference, maximizing shared speaker-samples. */
        val speakerMapping: Map<String, String>,
        /** Hypothesis to reference, independently maximizing the sum of per-pair Jaccard similarities. */
        val jerSpeakerMapping: Map<String, String>,
        /** An unmatched reference speaker has error 1; an unmatched hypothesis adds no separate term. */
        val jerByReferenceSpeaker: Map<String, Double>
    ) {
        val der: Double? get() {
            if (referenceSpeakerSamples == 0L) return null
            val errors = missedSpeakerSamples.toBigInteger() + falseSpeakerSamples.toBigInteger() +
                confusedSpeakerSamples.toBigInteger()
            return errors.toDouble() / referenceSpeakerSamples
        }

        val jer: Double? get() = jerByReferenceSpeaker.values.takeIf { it.isNotEmpty() }?.average()
    }

    /**
     * Score only the union of [uem], including reference silence within it. All ranges are nonempty, half-open,
     * and nonnegative. Only reference speakers with activity inside [uem] enter the JER mean. Repeated or
     * overlapping turns of one label count once. Speaker-sample counts must fit in a Long (checked).
     */
    fun score(reference: List<Turn>, predicted: List<Turn>, uem: List<Span>): Report {
        val totals = sweep(events(reference, predicted, uem))
        val pairs = SpeakerPairs(totals)
        val derPairs = pairs.derAssignment()
        val jerPairs = pairs.jerAssignment()
        // The cardinality term is fixed before mapping; the matched co-activity is the only correction.
        val correct = derPairs.indices.sumOf { pairs.intersection(it, derPairs[it]) }
        return Report(
            scoredSamples = totals.samples,
            referenceSpeakerSamples = totals.referenceSpeakerSamples,
            missedSpeakerSamples = totals.misses,
            falseSpeakerSamples = totals.falseAlarms,
            confusedSpeakerSamples = totals.potentiallyCorrect - correct,
            unknownSpeakerSamples = totals.unknown,
            vad = totals.vad.toCounts(),
            overlap = totals.overlap.toCounts(),
            speakerMapping = pairs.mapping(derPairs),
            jerSpeakerMapping = pairs.mapping(jerPairs),
            jerByReferenceSpeaker = pairs.refs.indices.associate { row ->
                pairs.refs[row] to pairs.jaccardError(row, jerPairs[row])
            }
        )
    }

    private enum class Track { REFERENCE, PREDICTED, UEM }

    private data class Event(val at: Long, val track: Track, val label: String?, val delta: Int)

    private fun events(reference: List<Turn>, predicted: List<Turn>, uem: List<Span>): List<Event> = buildList {
        fun addRange(start: Long, end: Long, track: Track, label: String?) {
            require(0 <= start && start < end) { "Invalid half-open sample range" }
            add(Event(start, track, label, 1))
            add(Event(end, track, label, -1))
        }
        for (span in uem) addRange(span.start, span.end, Track.UEM, null)
        for (turn in reference) {
            require(!turn.speaker.isNullOrBlank()) { "Reference speakers require an identity" }
            addRange(turn.start, turn.end, Track.REFERENCE, turn.speaker)
        }
        for (turn in predicted) {
            require(turn.speaker?.isNotBlank() != false) { "Use null for a hypothesis without identity" }
            addRange(turn.start, turn.end, Track.PREDICTED, turn.speaker)
        }
    }.sortedBy(Event::at)

    private fun sweep(events: List<Event>): Totals {
        val totals = Totals()
        val ref = mutableMapOf<String, Int>()
        val pred = mutableMapOf<String, Int>()
        var uemDepth = 0
        var unknownDepth = 0
        var previous = 0L
        for (event in events) {
            if (event.at > previous && uemDepth > 0) {
                totals.observe(event.at - previous, ref.keys, pred.keys, unknownDepth > 0)
            }
            // Coincident endpoints contribute no width, so every change is applied before the next region.
            when (event.track) {
                Track.UEM -> uemDepth += event.delta
                Track.REFERENCE -> adjust(ref, checkNotNull(event.label), event.delta)
                Track.PREDICTED -> {
                    val label = event.label
                    if (label == null) unknownDepth += event.delta else adjust(pred, label, event.delta)
                }
            }
            previous = event.at
        }
        return totals
    }

    private fun adjust(active: MutableMap<String, Int>, label: String, delta: Int) {
        val depth = (active[label] ?: 0) + delta
        if (depth == 0) active.remove(label) else active[label] = depth
    }

    private class Activity {
        private var hits = 0L
        private var misses = 0L
        private var falseAlarms = 0L

        fun observe(length: Long, reference: Boolean, predicted: Boolean) {
            when {
                reference && predicted -> hits += length
                reference -> misses += length
                predicted -> falseAlarms += length
            }
        }

        fun toCounts(): Counts = Counts(hits, misses, falseAlarms)
    }

    private class Totals {
        var samples = 0L
        var referenceSpeakerSamples = 0L
        var misses = 0L
        var falseAlarms = 0L
        var potentiallyCorrect = 0L
        var unknown = 0L
        val vad = Activity()
        val overlap = Activity()
        val reference = mutableMapOf<String, Long>()
        val predicted = mutableMapOf<String, Long>()
        val shared = mutableMapOf<String, MutableMap<String, Long>>()

        fun observe(length: Long, ref: Set<String>, pred: Set<String>, hasUnknown: Boolean) {
            val r = ref.size
            val p = pred.size.toLong() + if (hasUnknown) 1 else 0
            samples += length
            referenceSpeakerSamples = Math.addExact(referenceSpeakerSamples, Math.multiplyExact(length, r.toLong()))
            misses += length * (r - p).coerceAtLeast(0)
            falseAlarms = Math.addExact(falseAlarms, Math.multiplyExact(length, (p - r).coerceAtLeast(0)))
            potentiallyCorrect += length * minOf(r.toLong(), p)
            if (hasUnknown) unknown += length
            vad.observe(length, r >= 1, p >= 1)
            overlap.observe(length, r >= 2, p >= 2)
            for (speaker in pred) addDuration(predicted, speaker, length)
            for (speaker in ref) {
                addDuration(reference, speaker, length)
                if (pred.isEmpty()) continue
                val intersections = shared.getOrPut(speaker) { mutableMapOf() }
                for (other in pred) addDuration(intersections, other, length)
            }
        }

        private fun addDuration(durations: MutableMap<String, Long>, label: String, length: Long) {
            durations[label] = (durations[label] ?: 0) + length
        }
    }

    private class SpeakerPairs(private val totals: Totals) {
        val refs = totals.reference.keys.sorted()
        // Hypotheses without a positive intersection can never improve either assignment.
        private val preds = totals.shared.values.flatMapTo(sortedSetOf()) { it.keys }.toList()
        private val shared = Array(refs.size) { row ->
            val byHypothesis = totals.shared[refs[row]]
            LongArray(preds.size) { column -> byHypothesis?.get(preds[column]) ?: 0L }
        }

        fun intersection(row: Int, column: Int): Long = if (column < 0) 0 else shared[row][column]

        private fun union(row: Int, column: Int): Long =
            totals.reference.getValue(refs[row]) + (totals.predicted.getValue(preds[column]) - shared[row][column])

        fun derAssignment(): IntArray {
            // The integer objective must preserve a one-sample advantage even beyond 2^53.
            val costs = Array(refs.size) { row -> Array(preds.size) { -shared[row][it].toBigInteger() } }
            return Assignment(refs.size, preds.size, BigInteger.ZERO, BigInteger::add, BigInteger::subtract) {
                row, column -> costs[row][column]
            }.solve()
        }

        fun jerAssignment(): IntArray {
            val costs = Array(refs.size) { row ->
                DoubleArray(preds.size) { column -> -shared[row][column].toDouble() / union(row, column) }
            }
            return Assignment(refs.size, preds.size, 0.0, Double::plus, Double::minus) { row, column ->
                costs[row][column]
            }.solve()
        }

        fun jaccardError(row: Int, column: Int): Double {
            if (intersection(row, column) == 0L) return 1.0
            val union = union(row, column)
            return (union - shared[row][column]).toDouble() / union
        }

        fun mapping(assignment: IntArray): Map<String, String> = buildMap {
            for (row in assignment.indices) {
                val column = assignment[row]
                if (intersection(row, column) > 0) put(preds[column], refs[row])
            }
        }
    }

    /** Rectangular Hungarian assignment with zero-cost padding if references outnumber hypotheses. */
    private class Assignment<T : Comparable<T>>(
        private val rows: Int, private val columns: Int, private val zero: T,
        private val add: (T, T) -> T, private val subtract: (T, T) -> T, private val cost: (Int, Int) -> T
    ) {
        private val width = maxOf(rows, columns)
        private val rowPrice = MutableList(rows + 1) { zero }
        private val columnPrice = MutableList(width + 1) { zero }
        private val rowAt = IntArray(width + 1)
        private val via = IntArray(width + 1)

        fun solve(): IntArray {
            val assigned = IntArray(rows) { -1 }
            if (columns == 0) return assigned
            for (row in 1..rows) insert(row)
            for (column in 1..columns) {
                val row = rowAt[column]
                if (row > 0) assigned[row - 1] = column - 1
            }
            return assigned
        }

        private fun insert(row: Int) {
            rowAt[0] = row
            val best = MutableList<T?>(width + 1) { null }
            val seen = BooleanArray(width + 1)
            var column = 0
            do {
                seen[column] = true
                val next = closest(column, best, seen)
                val step = checkNotNull(best[next])
                for (c in 0..width) {
                    if (seen[c]) {
                        rowPrice[rowAt[c]] = add(rowPrice[rowAt[c]], step)
                        columnPrice[c] = subtract(columnPrice[c], step)
                    } else {
                        best[c] = subtract(checkNotNull(best[c]), step)
                    }
                }
                column = next
            } while (rowAt[column] != 0)
            do {
                val previous = via[column]
                rowAt[column] = rowAt[previous]
                column = previous
            } while (column != 0)
        }

        private fun closest(column: Int, best: MutableList<T?>, seen: BooleanArray): Int {
            val at = rowAt[column]
            var next = 0
            for (c in 1..width) {
                if (seen[c]) continue
                val edge = if (c <= columns) cost(at - 1, c - 1) else zero
                val reduced = subtract(subtract(edge, rowPrice[at]), columnPrice[c])
                val old = best[c]
                val candidate = if (old == null || reduced < old) {
                    best[c] = reduced
                    via[c] = column
                    reduced
                } else old
                if (next == 0 || candidate < checkNotNull(best[next])) next = c
            }
            return next
        }
    }

    private fun rate(numerator: Long, denominator: Long): Double? =
        if (denominator == 0L) null else numerator.toDouble() / denominator
}
