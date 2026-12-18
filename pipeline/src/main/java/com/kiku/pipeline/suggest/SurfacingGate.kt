package com.kiku.pipeline.suggest

import com.kiku.core.Evidence
import com.kiku.core.SuggestionDecision
import com.kiku.core.TriggerKind
import com.kiku.core.Verbosity

/**
 * The four-axis surfacing gate (ADR-0008).
 *
 * This is deliberately a pure function over (scores, evidence, recent angles, cooldown): it is the part that
 * decides whether the feature is bearable, so it is unit-testable without a model, a phone, or a network.
 *
 * Every rejection carries a reason, because a suppressed suggestion that was *nearly* shown is the most
 * useful debugging signal the suggestion feature has.
 */
class SurfacingGate(
    private val baseThreshold: Double = 0.55
) {

    /**
     * @param scores the four axis scores in 0..1, produced by the gate's own scoring call
     * @param evidence retrieved chunks; empty evidence rejects outright
     * @param recentAngles angles already shown this session
     * @param msSinceLastShown milliseconds since the last shown suggestion, or null if none shown yet
     * @param bypass true only when the reader asked (ADR-0023). Skips novelty, repetition, cooldown and the
     *   axis thresholds — but never skips the evidence requirement, because an empty card is worse than no card.
     * @param thresholdBonus a perspective or source penalty added before the verbosity multiplier. ADR-0026's
     *   correction to the owner uses +0.15; feedback on a source adds its own bounded bonus.
     */
    fun decide(
        scores: AxisScores,
        evidence: List<Evidence>,
        trigger: TriggerKind,
        recentAngles: List<String>,
        candidateAngle: String,
        msSinceLastShown: Long?,
        verbosity: Verbosity,
        bypass: Boolean = false,
        thresholdBonus: Double = 0.0
    ): SuggestionDecision {
        val threshold = ((baseThreshold + thresholdBonus) * verbosity.thresholdMultiplier).coerceIn(0.0, 1.0)

        fun reject(why: String) = SuggestionDecision(
            shouldSurface = false,
            relevance = scores.relevance,
            helpfulness = scores.helpfulness,
            timing = scores.timing,
            novelty = scores.novelty,
            reason = why,
            trigger = trigger
        )

        // Evidence is required even on a bypass: a card with nothing behind it must never render.
        if (evidence.isEmpty()) return reject("no evidence retrieved")
        if (bypass) {
            return SuggestionDecision(
                shouldSurface = true,
                relevance = scores.relevance,
                helpfulness = scores.helpfulness,
                timing = scores.timing,
                novelty = scores.novelty,
                reason = "gate bypassed: the reader asked",
                trigger = trigger
            )
        }
        // Novelty is checked once, through the weakest-axis rule below — not here as well, which used to
        // produce two different rejection reasons for the same value.
        if (candidateAngle in recentAngles) return reject("angle already shown this session")

        // Cooldown is checked last: a repeated angle should be reported as repetition, not as impatience.
        if (msSinceLastShown != null && msSinceLastShown < verbosity.cooldownMs) {
            return reject("cooldown: ${msSinceLastShown / 1000}s of ${verbosity.cooldownMs / 1000}s elapsed")
        }

        // Every axis must clear the threshold; the minimum decides, not the mean.
        val weakest = listOf(
            "relevance" to scores.relevance,
            "helpfulness" to scores.helpfulness,
            "timing" to scores.timing,
            "novelty" to scores.novelty
        ).minBy { it.second }

        if (weakest.second < threshold) {
            return reject("weakest axis ${weakest.first} ${fmt(weakest.second)} below ${fmt(threshold)}")
        }

        return SuggestionDecision(
            shouldSurface = true,
            relevance = scores.relevance,
            helpfulness = scores.helpfulness,
            timing = scores.timing,
            novelty = scores.novelty,
            reason = "all axes above ${fmt(threshold)} (weakest ${weakest.first})",
            trigger = trigger
        )
    }

    private fun fmt(v: Double): String = "%.2f".format(v)
}

/** The four axes, each 0..1, produced by the scoring call that reads the conversation state and evidence. */
data class AxisScores(
    val relevance: Double,
    val helpfulness: Double,
    val timing: Double,
    val novelty: Double
)
