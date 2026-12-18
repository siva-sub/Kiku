package com.kiku.pipeline.suggest

import com.kiku.core.Perspective
import com.kiku.core.SuggestionKind

/**
 * Eligibility before scoring (ADR-0026).
 *
 * The gate answers "is this good enough right now?"; this answers "is this kind of card even allowed for this
 * kind of claim?". Keeping them separate means the axes stay comparable and a suppressed pushback can name
 * either reason.
 */
object PerspectivePolicy {

    private val allowed: Map<Perspective, Set<SuggestionKind>> = mapOf(
        Perspective.THEIR_CLAIM to setOf(SuggestionKind.SURFACE, SuggestionKind.PUSHBACK, SuggestionKind.RECALL),
        Perspective.MY_CLAIM to setOf(SuggestionKind.SURFACE, SuggestionKind.PUSHBACK, SuggestionKind.RECALL),
        Perspective.ADDRESSED_TO_ME to setOf(SuggestionKind.SURFACE, SuggestionKind.RECALL),
        Perspective.AMBIENT to setOf(SuggestionKind.SURFACE, SuggestionKind.RECALL)
    )

    fun allows(perspective: Perspective, kind: SuggestionKind): Boolean =
        allowed[perspective]?.contains(kind) ?: false

    /**
     * Extra threshold a kind must clear for this perspective. Correcting the owner is allowed, but it has to be
     * clearly right: nobody wants to be contradicted by a model that is merely plausible.
     */
    fun thresholdBonus(perspective: Perspective, kind: SuggestionKind): Double =
        if (perspective == Perspective.MY_CLAIM && kind == SuggestionKind.PUSHBACK) 0.15 else 0.0

    /**
     * Cooldown is tracked per (perspective, angle): a pushback on a fresh claim must not be blocked by a topic
     * card shown ten seconds earlier, and must not block it either.
     */
    fun cooldownKey(perspective: Perspective, angle: String): String =
        "${perspective.name.lowercase()}|${angle.trim().lowercase()}"
}
