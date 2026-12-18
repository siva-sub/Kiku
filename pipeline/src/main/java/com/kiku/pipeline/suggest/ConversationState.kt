package com.kiku.pipeline.suggest

/**
 * The local running view of a meeting (ADR-0008/ADR-0016).
 *
 * It is deliberately derived from the transcript rather than invented by a model: the topic, questions,
 * tensions and decisions are the sentences that were actually said, bounded and deduplicated. That keeps the
 * title and the gate free, and makes the state testable without a runtime.
 */
data class ConversationState(
    val currentTopic: String = "",
    val shortSummary: String = "",
    val openQuestions: List<String> = emptyList(),
    val activeTensions: List<String> = emptyList(),
    val recentDecisions: List<String> = emptyList(),
    val themGoals: List<String> = emptyList(),
    /** Angles already surfaced, so the gate can reject a repeat (ADR-0008). */
    val recentAngles: List<String> = emptyList(),
    val processedThroughUtteranceId: String? = null,
    /** True only for the current live trigger after a positive reader voice match. */
    val readerSpoke: Boolean = false
) {
    val isEmpty: Boolean
        get() = currentTopic.isBlank() && shortSummary.isBlank() && openQuestions.isEmpty() &&
            activeTensions.isEmpty() && recentDecisions.isEmpty() && themGoals.isEmpty()
}
