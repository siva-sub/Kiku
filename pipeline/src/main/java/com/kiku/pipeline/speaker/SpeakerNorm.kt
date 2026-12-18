package com.kiku.pipeline.speaker

import kotlin.math.sqrt

/**
 * Adaptive score normalisation for speaker matching (AS-norm, the same idea the speaker-verification models use).
 *
 * Raw cosine scores drift with how a voiceprint was enrolled and how many voices are enrolled. Normalising the
 * best score against the *other* enrolled voices turns "0.66 cosine" into "1.8 standard deviations above this
 * cohort", which is a scale a threshold can hold across enrolment sizes.
 *
 * The cohort here is the enrolled list minus the candidate, which is small and biased compared with a real
 * AS-norm cohort of thousands of impostor embeddings; the rule is therefore opt-in, needs at least
 * [MIN_COHORT] scores, and falls back to the raw rule when the cohort is degenerate.
 */
object SpeakerNorm {

    const val MIN_COHORT = 3

    data class Calibration(val mean: Double, val deviation: Double)

    /** Cohort statistics, or null when there are too few scores or they carry no variance. */
    fun calibration(cohort: List<Double>): Calibration? {
        if (cohort.size < MIN_COHORT) return null
        val mean = cohort.average()
        val variance = cohort.sumOf { (it - mean) * (it - mean) } / cohort.size
        val deviation = sqrt(variance)
        if (deviation < 1e-6) return null
        return Calibration(mean, deviation)
    }

    fun zScore(score: Double, calibration: Calibration): Double =
        (score - calibration.mean) / calibration.deviation

    /**
     * Normalised scores for every candidate, or null when the cohort is unusable and the raw rule should run.
     * The candidate being scored is left out of its own cohort.
     */
    fun normalise(scores: Map<String, Double>): Map<String, Double>? {
        if (scores.size < MIN_COHORT + 1) return null
        return scores.mapValues { (person, score) ->
            val cohort = scores.filterKeys { it != person }.values.toList()
            val calibration = calibration(cohort) ?: return null
            zScore(score, calibration)
        }
    }
}
