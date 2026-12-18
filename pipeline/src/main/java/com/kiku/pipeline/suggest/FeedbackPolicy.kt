package com.kiku.pipeline.suggest

import com.kiku.core.Perspective
import com.kiku.core.SuggestionFeedback
import com.kiku.core.Verbosity

/**
 * Feedback changes the gate's bar for one source, for the rest of the session (ADR-0008).
 *
 * The bump is capped: a reader who taps "not helpful" three times should see fewer cards from that file, not
 * make the file unreachable forever. Every decision is recorded with the bonus it produced, so the effect is
 * explicable after the fact.
 */
class FeedbackPolicy(
    private val bump: Double = 0.10,
    private val maximumBonus: Double = 0.30
) {

    data class Record(
        val suggestionId: String,
        val sourceFile: String,
        val feedback: SuggestionFeedback,
        val bonusAfter: Double,
        val atMs: Long
    )

    private val bonuses = mutableMapOf<String, Double>()
    val records = mutableListOf<Record>()

    fun onFeedback(suggestionId: String, sourceFile: String, feedback: SuggestionFeedback, atMs: Long) {
        val source = sourceFile.trim()
        if (feedback == SuggestionFeedback.NOT_HELPFUL) {
            bonuses[source] = ((bonuses[source] ?: 0.0) + bump).coerceAtMost(maximumBonus)
        }
        records += Record(suggestionId, source, feedback, bonuses[source] ?: 0.0, atMs)
    }

    fun thresholdBonus(sourceFile: String): Double = bonuses[sourceFile.trim()] ?: 0.0

    fun reset() {
        bonuses.clear()
        records.clear()
    }
}

/**
 * ADR-0026's per-`(perspective, angle)` cooldown.
 *
 * A pushback on a fresh claim must not be blocked by a topic card shown ten seconds earlier, and the reverse is
 * also true. Keying on both means "one beat per idea", not "one card per meeting".
 */
class CooldownTracker {

    private val lastShownAtMs = mutableMapOf<String, Long>()

    fun canShow(perspective: Perspective, angle: String, verbosity: Verbosity, atMs: Long): Boolean {
        val last = lastShownAtMs[key(perspective, angle)] ?: return true
        return atMs - last >= verbosity.cooldownMs
    }

    fun record(perspective: Perspective, angle: String, atMs: Long) {
        lastShownAtMs[key(perspective, angle)] = atMs
    }

    fun lastShownAtMs(perspective: Perspective, angle: String): Long? = lastShownAtMs[key(perspective, angle)]

    fun reset() = lastShownAtMs.clear()

    private fun key(perspective: Perspective, angle: String): String =
        PerspectivePolicy.cooldownKey(perspective, angle)
}
