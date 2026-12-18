package com.kiku.pipeline.diarize

import kotlin.math.sqrt

/**
 * Joins the speaker labels of separately-diarized chunks into recording-wide speakers (ADR-0006, ADR-0031).
 * Who labels up to four speakers per five-minute section, and its numbering is local to each call.
 */
object CrossChunkSpeakers {

    data class ChunkSpeaker(
        val chunk: Int,
        val local: Int,
        /** Unit embeddings of the speech this local speaker produced inside this chunk. */
        val embeddings: List<FloatArray>,
        /** Absolute start of the speaker's first turn in this chunk, for stable ordering. */
        val firstStartMs: Long
    )

    data class Rules(
        /** Same person across chunks: embed the same voice, so the threshold is a verification threshold. */
        val threshold: Double = 0.70,
        /** Give each linked local centroid equal weight instead of favoring recent chunks. */
        val cumulativeCentroid: Boolean = false
    )

    private data class LocalCentroid(val uid: Pair<Int, Int>, val vector: DoubleArray)

    private val ChunkSpeaker.uid: Pair<Int, Int> get() = chunk to local

    /**
     * Links each nonoverlapping chunk against only prior chunks, with at most one local per global ID.
     * Fresh IDs follow first appearance. Ambiguous UIDs and malformed embedding rows have no mapping.
     */
    fun merge(speakers: List<ChunkSpeaker>, rules: Rules = Rules()): Map<Pair<Int, Int>, Int> {
        val counts = speakers.groupingBy { it.uid }.eachCount()
        val chunks = speakers.sortedWith(compareBy({ it.firstStartMs }, { it.chunk }, { it.local }))
            .groupBy { it.chunk }
        val centroids = mutableListOf<DoubleArray>()
        val cumulativeSums = if (rules.cumulativeCentroid) mutableListOf<DoubleArray>() else null
        val result = linkedMapOf<Pair<Int, Int>, Int>()
        for (chunk in chunks.values) {
            val locals = validLocals(chunk, counts, centroids.firstOrNull()?.size)
            val matches = match(locals, centroids, rules.threshold)
            locals.forEachIndexed { index, local ->
                val prior = matches[index]
                if (prior < 0) {
                    result[local.uid] = centroids.size
                    centroids += local.vector
                    cumulativeSums?.add(local.vector.copyOf())
                } else {
                    centroids[prior] = if (cumulativeSums == null) {
                        blend(centroids[prior], local.vector)
                    } else {
                        accumulate(cumulativeSums[prior], local.vector) ?: centroids[prior]
                    }
                    result[local.uid] = prior
                }
            }
        }
        return result
    }

    private fun validLocals(
        speakers: List<ChunkSpeaker>,
        counts: Map<Pair<Int, Int>, Int>,
        priorDimension: Int?
    ): List<LocalCentroid> {
        val locals = mutableListOf<LocalCentroid>()
        // One embedder serves the recording; the first usable row establishes its dimension.
        var dimension = priorDimension
        for (speaker in speakers) {
            val uid = speaker.uid
            if (counts[uid] != 1) continue
            val vector = centroid(speaker.embeddings) ?: continue
            if (dimension != null && dimension != vector.size) continue
            dimension = vector.size
            locals += LocalCentroid(uid, vector)
        }
        return locals
    }

    private fun centroid(embeddings: List<FloatArray>): DoubleArray? {
        val size = embeddings.firstOrNull()?.size ?: return null
        if (size == 0) return null
        val mean = DoubleArray(size)
        for (embedding in embeddings) {
            if (embedding.size != size) return null
            var squares = 0.0
            for (value in embedding) squares += value.toDouble() * value
            val norm = sqrt(squares)
            if (!norm.isFinite() || norm == 0.0) return null
            for (index in mean.indices) mean[index] += embedding[index] / norm
        }
        return normalize(mean)
    }

    private fun blend(first: DoubleArray, second: DoubleArray): DoubleArray =
        normalize(DoubleArray(first.size) { first[it] + second[it] }) ?: first

    private fun accumulate(sum: DoubleArray, local: DoubleArray): DoubleArray? {
        for (index in sum.indices) sum[index] += local[index]
        // Normalize a copy for matching; the accumulator must retain the weight of past votes.
        return normalize(sum.copyOf())
    }

    private fun normalize(vector: DoubleArray): DoubleArray? {
        val norm = sqrt(vector.sumOf { it * it })
        if (!norm.isFinite() || norm == 0.0) return null
        for (index in vector.indices) vector[index] /= norm
        return vector
    }

    private fun cosine(first: DoubleArray, second: DoubleArray): Double {
        var dot = 0.0
        for (index in first.indices) dot += first[index] * second[index]
        return dot.coerceIn(-1.0, 1.0)
    }

    private fun match(locals: List<LocalCentroid>, prior: List<DoubleArray>, threshold: Double): IntArray {
        if (locals.isEmpty() || prior.isEmpty() || !threshold.isFinite()) return IntArray(locals.size) { -1 }
        val costs = Array(locals.size) { row ->
            DoubleArray(prior.size) { col ->
                val similarity = cosine(locals[row].vector, prior[col])
                // Ineligible edges cost more than taking an always-available fresh ID (cost zero).
                if (similarity >= threshold) -similarity else 1.0
            }
        }
        return Assignment(costs).solve()
    }

    // Keep tie-breaking separate so it cannot outweigh a real similarity difference.
    private data class Cost(val voice: Double, val oldRank: Long = 0) : Comparable<Cost> {
        operator fun plus(other: Cost) = Cost(voice + other.voice, oldRank + other.oldRank)
        operator fun minus(other: Cost) = Cost(voice - other.voice, oldRank - other.oldRank)
        override fun compareTo(other: Cost): Int = when {
            voice < other.voice -> -1
            voice > other.voice -> 1
            else -> oldRank.compareTo(other.oldRank)
        }
    }

    /** Rectangular Hungarian assignment: O(locals² × (prior + locals)), with a fresh slot for every local. */
    private class Assignment(private val costs: Array<DoubleArray>) {
        private val oldCount = costs.first().size
        private val columnCount = oldCount + costs.size
        // Index zero is the temporary starting column of each augmenting path, not a real speaker.
        private val owner = IntArray(columnCount + 1)
        private val rowPotential = Array(costs.size + 1) { Cost(0.0) }
        private val columnPotential = Array(columnCount + 1) { Cost(0.0) }

        fun solve(): IntArray {
            for (row in 1..costs.size) augment(row)
            val matches = IntArray(costs.size) { -1 }
            for (column in 1..oldCount) {
                val row = owner[column]
                if (row != 0) matches[row - 1] = column - 1
            }
            return matches
        }

        private fun augment(row: Int) {
            owner[0] = row
            val slack = Array(columnCount + 1) { Cost(Double.POSITIVE_INFINITY) }
            val previous = IntArray(columnCount + 1)
            val visited = BooleanArray(columnCount + 1)
            var column = 0
            do {
                visited[column] = true
                val next = bestStep(column, slack, previous, visited)
                shiftPotentials(slack[next], slack, visited)
                column = next
            } while (owner[column] != 0)
            while (column != 0) {
                val from = previous[column]
                owner[column] = owner[from]
                column = from
            }
        }

        private fun bestStep(column: Int, slack: Array<Cost>, previous: IntArray, visited: BooleanArray): Int {
            val row = owner[column]
            var next = 0
            for (candidate in 1..columnCount) {
                if (visited[candidate]) continue
                val cost = if (candidate <= oldCount) {
                    Cost(costs[row - 1][candidate - 1], candidate.toLong() - oldCount - 1)
                } else {
                    Cost(0.0)
                }
                val reduced = cost - rowPotential[row] - columnPotential[candidate]
                if (reduced < slack[candidate]) {
                    slack[candidate] = reduced
                    previous[candidate] = column
                }
                // Strict comparison keeps earlier columns (older IDs) first on remaining ties.
                if (slack[candidate] < slack[next]) next = candidate
            }
            return next
        }

        private fun shiftPotentials(step: Cost, slack: Array<Cost>, visited: BooleanArray) {
            for (column in 0..columnCount) {
                if (visited[column]) {
                    val row = owner[column]
                    rowPotential[row] = rowPotential[row] + step
                    columnPotential[column] = columnPotential[column] - step
                } else {
                    slack[column] = slack[column] - step
                }
            }
        }
    }
}
