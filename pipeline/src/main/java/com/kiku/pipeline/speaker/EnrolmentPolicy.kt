package com.kiku.pipeline.speaker

import com.kiku.core.SpeakerId
import com.kiku.core.Voiceprint
import kotlin.math.sqrt

/**
 * Builds a usable voiceprint from enrolment segments, rejecting the one bad take (ADR-0021, revised).
 *
 * Enrolment used to average whatever was recorded: a cough, a door, or two prompts from a different distance
 * pulled the centroid and made every later match noisy. The policy makes the accepted evidence explicit — at
 * least two segments and six seconds of speech, each within a cosine distance of the group — and reports what
 * it rejected instead of silently averaging it in.
 */
object EnrolmentPolicy {
    const val MIN_WINDOW_MS = 1_500L

    data class Rules(
        val minSamples: Int = SpeakerEvidence.MIN_SEGMENTS,
        val minTotalMs: Long = SpeakerEvidence.NAMING_MS,
        /** Maximum pairwise cosine distance between retained samples. */
        val maxDistance: Double = 0.45,
        /** Spread is capped so a noisy enrolment cannot relax a person's acceptance floor without bound. */
        val maxSpread: Double = 0.20
    )

    /** Preserve prompt identity when several non-overlapping windows came from a single answer. */
    data class Sample(val index: Int, val durationMs: Long, val embedding: FloatArray, val prompt: Int = index)

    data class Outcome(
        val accepted: List<Sample>,
        val rejected: List<Int>,
        val centroid: FloatArray?,
        val spread: Double,
        val reason: String? = null
    ) {
        val acceptedIndexes: List<Int> get() = accepted.map { it.index }

        /** The exact validated centroid, without embedding a second time or mixing model spaces. */
        fun voiceprint(person: SpeakerId, modelId: String, nowMs: Long): Voiceprint {
            val mean = requireNotNull(centroid) { reason ?: "Record the prompts again" }
            return Voiceprint(person, mean.copyOf(), spread, accepted.size, modelId, nowMs)
        }
    }

    fun build(samples: List<Sample>, rules: Rules = Rules()): Outcome {
        val usable = samples.filter { sample ->
            sample.durationMs >= MIN_WINDOW_MS && sample.embedding.all { it.isFinite() } &&
                norm(sample.embedding) > 0.0
        }
        val accepted = consistent(usable, rules)
        if (usable.size >= rules.minSamples && accepted.size < rules.minSamples) {
            return failed(samples, "The voices disagree. Record again with only one person speaking.")
        }
        if (accepted.sumOf { it.durationMs } < rules.minTotalMs) {
            return failed(samples, "at least ${rules.minTotalMs} ms of speech")
        }
        if (accepted.map { it.prompt }.distinct().size < rules.minSamples) {
            return failed(samples, "Speak clearly for at least ${rules.minSamples} different prompts.")
        }
        val mean = centroid(accepted.map { it.embedding }) ?: return failed(samples, "No usable voice embedding")
        val acceptedIds = accepted.map { it.index }.toSet()
        val rejected = samples.map { it.index }.filterNot { it in acceptedIds }
        val spread = accepted
            .map { 1.0 - SpeakerMatching.cosine(it.embedding, mean) }
            .average()
            .coerceIn(0.0, rules.maxSpread)
        return Outcome(accepted, rejected, mean, spread)
    }

    /** Compare actual takes, not a centroid pulled toward the outlier. Ties and chains are not a voice. */
    private fun consistent(samples: List<Sample>, rules: Rules): List<Sample> {
        fun agrees(a: Sample, b: Sample) = SpeakerMatching.cosine(a.embedding, b.embedding) >= 1.0 - rules.maxDistance
        val group = samples.filter { seed -> samples.count { agrees(seed, it) } > samples.size / 2 }
        if (group.size <= samples.size / 2) return emptyList()
        return group.takeIf { it.all { a -> group.all { b -> agrees(a, b) } } }.orEmpty()
    }

    private fun failed(samples: List<Sample>, reason: String) =
        Outcome(emptyList(), samples.map { it.index }, null, 0.0, reason)

    /** Mean of the unit embeddings, re-normalised; null when the mean is degenerate. */
    private fun centroid(embeddings: List<FloatArray>): FloatArray? {
        val size = embeddings.first().size
        if (embeddings.any { it.size != size }) return null
        val mean = FloatArray(size)
        for (embedding in embeddings) {
            val norm = norm(embedding)
            if (norm == 0.0) continue
            for (index in 0 until size) mean[index] += (embedding[index] / norm).toFloat()
        }
        val norm = norm(mean)
        if (norm == 0.0) return null
        return FloatArray(size) { mean[it] / norm.toFloat() }
    }

    private fun norm(vector: FloatArray): Double {
        var sum = 0.0
        for (value in vector) sum += value.toDouble() * value
        return sqrt(sum)
    }
}
