package com.kiku.pipeline.suggest

import com.kiku.core.TriggerKind

/**
 * The local trigger detector from ADR-0008: eight OpenOats kinds collapse to question, claim and topic.
 *
 * It runs on every finished utterance, so it is a handful of string checks and nothing more. The gate and the
 * generator only run after it returns a trigger, which is what keeps idle conversation from costing a call.
 */
object TriggerDetector {

    private val questionStarts = listOf(
        "what ", "how ", "why ", "should ", "could ", "would ", "which ", "when ", "where ", "who ",
        "can you", "do you", "are you", "is there", "did you"
    )
    private val decisionPhrases = listOf(
        "should we", "let's go with", "i think we should", "we need to decide", "which one"
    )
    private val claimPhrases = listOf(
        "i think", "i assume", "i believe", "probably", "but ", "however", "i disagree",
        "that's not", "the problem is", "it seems", "it looks like"
    )
    private val topicWords = listOf(
        "customer", "user", "pain point", "market", "distribution", "pricing", "price", "mvp",
        "feature", "retention", "churn", "renewal", "budget", "roadmap", "hiring", "security"
    )
    private val decisionMarkers = listOf(
        "let's go with", "we decided", "we'll go with", "we are going with", "agreed", "decision is"
    ).map { Regex("\\b${Regex.escape(it)}\\b") }
    private val goalMarkers = listOf(
        "we need", "we want", "our goal", "we're trying to", "we are trying to", "we'd like"
    )
    private val tensionMarkers = listOf(
        "but ", "however", "i disagree", "that's not", "the problem is", "concern", "risk"
    )

    fun detect(text: String): TriggerKind? {
        val lower = text.lowercase().trim()
        if (lower.isEmpty()) return null
        return when {
            isQuestion(lower) -> TriggerKind.QUESTION
            significantDecision(lower) -> TriggerKind.TOPIC
            claimPhrases.any { lower.contains(it) } -> TriggerKind.CLAIM
            topicWords.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(lower) } -> TriggerKind.TOPIC
            else -> null
        }
    }

    /** A question aimed at the reader, which ADR-0026 makes the most helpful perspective to answer. */
    fun addressedToOwner(text: String): Boolean {
        val lower = text.lowercase()
        return isQuestion(lower) && Regex("\\b(you|your)\\b").containsMatchIn(lower)
    }

    fun isDecision(text: String): Boolean {
        val lower = text.lowercase()
        return RegionalCues.decision(lower) || decisionMarkers.any { it.containsMatchIn(lower) }
    }

    private fun significantDecision(lower: String): Boolean =
        RegionalCues.decision(lower) || isDecision(lower) && lower.count { it.isWhitespace() } >= 3

    fun isGoal(text: String): Boolean {
        val lower = text.lowercase()
        return goalMarkers.any { lower.contains(it) }
    }

    fun isTension(text: String): Boolean {
        val lower = text.lowercase()
        return claimPhrases.any { lower.contains(it) } || tensionMarkers.any { lower.contains(it) }
    }

    /** A real question, without treating a decision statement as one. Used by conversation state. */
    fun asksQuestion(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("?") || RegionalCues.question(lower) || questionStarts.any { lower.startsWith(it) }
    }

    private fun isQuestion(lower: String): Boolean =
        asksQuestion(lower) || decisionPhrases.any { lower.contains(it) }
}
