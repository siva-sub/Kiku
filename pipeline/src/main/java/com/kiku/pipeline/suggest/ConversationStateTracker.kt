package com.kiku.pipeline.suggest

import com.kiku.core.Stream
import com.kiku.core.Utterance

/**
 * Maintains [ConversationState] from finished utterances without a model call (ADR-0008/0016).
 *
 * Bounded on purpose: a handful of questions, tensions and decisions, the last three utterances as a summary,
 * and the eight most recent angles. An unbounded "memory" would grow with the meeting and make the gate slower
 * exactly when the meeting is busiest.
 */
class ConversationStateTracker {

    var state: ConversationState = ConversationState()
        private set

    fun onUtterance(utterance: Utterance): ConversationState {
        val text = utterance.displayText.trim()
        val topic = topicOf(text)
        val summary = (state.shortSummary.split(" · ") + text)
            .filter { it.isNotBlank() }
            .takeLast(3)
            .joinToString(" · ")
            .take(SUMMARY_LIMIT)

        state = state.copy(
            currentTopic = topic ?: state.currentTopic,
            shortSummary = summary,
            openQuestions = if (TriggerDetector.asksQuestion(text)) {
                append(state.openQuestions, text)
            } else {
                state.openQuestions
            },
            activeTensions = if (TriggerDetector.isTension(text)) {
                append(state.activeTensions, text)
            } else {
                state.activeTensions
            },
            recentDecisions = if (TriggerDetector.isDecision(text)) {
                append(state.recentDecisions, text)
            } else {
                state.recentDecisions
            },
            themGoals = if (utterance.stream == Stream.THEM && TriggerDetector.isGoal(text)) {
                append(state.themGoals, text)
            } else {
                state.themGoals
            },
            processedThroughUtteranceId = utterance.id
        )
        return state
    }

    fun recordAngle(angle: String) {
        val trimmed = angle.trim()
        if (trimmed.isEmpty()) return
        state = state.copy(recentAngles = append(state.recentAngles, trimmed, MAX_ANGLES))
    }

    fun reset() {
        state = ConversationState()
    }

    private fun topicOf(text: String): String? {
        val lower = text.lowercase()
        val found = TOPIC_WORDS.filter { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(lower) }
        if (found.isEmpty()) return null
        return found.take(3).joinToString(", ") { it.replaceFirstChar(Char::uppercaseChar) }
    }

    private fun append(existing: List<String>, value: String, maxItems: Int = MAX_ITEMS): List<String> {
        val trimmed = value.take(ITEM_LIMIT)
        return (existing + trimmed).distinct().takeLast(maxItems)
    }

    private companion object {
        const val MAX_ITEMS = 4
        const val MAX_ANGLES = 8
        const val ITEM_LIMIT = 160
        const val SUMMARY_LIMIT = 240
        val TOPIC_WORDS = listOf(
            "pricing", "price", "renewal", "customer", "hiring", "security", "budget", "roadmap",
            "retention", "churn", "sso", "onboarding", "incident"
        )
    }
}
