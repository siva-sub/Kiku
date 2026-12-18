package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ThinkingLevel
import com.kiku.pipeline.query.QueryBudget
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.query.TranscriptAccess

/** A single pasted paragraph must not turn a recent-turn window into an unbounded upload. */
internal fun Utterance.forAssistance(): Utterance = if (displayText.length <= 1_000) this else {
    val excerpt = displayText.takeLast(1_000).dropWhile { it.isLowSurrogate() }
    copy(correctedText = excerpt)
}

/** One frozen, visible window for both prompts and citations. Never scan other meetings for a fallback. */
internal class MeetingEvidence(
    sessionId: String,
    window: List<Utterance>,
    private val knowledge: Retriever
) : Retriever, TranscriptAccess {
    private val turns = window.filter {
        it.sessionId == sessionId && !it.hiddenByUser && it.droppedReason == null && it.displayText.isNotBlank()
    }.map { it.forAssistance() }

    override fun byIds(ids: List<String>): List<Utterance> = turns.filter { it.id in ids }

    override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> {
        val matches = knowledge.retrieve(query, limit, minScore)
        if (matches.isNotEmpty()) return matches
        // Without a knowledge hit, rank actual utterances by term overlap and recency. The gate still
        // decides relevance; generation must cite an exact turn rather than its own conversation summary.
        val terms = terms(query)
        return turns.mapIndexed { index, turn ->
            val overlap = terms.intersect(terms(turn.displayText)).size.toDouble() / terms.size.coerceAtLeast(1)
            val recency = (index + 1).toDouble() / turns.size
            Evidence(
                sourceFile = "This meeting", headerBreadcrumb = turn.stamp,
                text = turn.displayText, score = (overlap + recency) / 2, chunkId = "turn-${index + 1}"
            )
        }.filter { it.score >= minScore }.sortedByDescending { it.score }.take(limit.coerceAtLeast(0))
    }

    private fun terms(text: String): Set<String> = text.lowercase().split(NON_WORD).filter { it.length > 2 }.toSet()

    private companion object {
        val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    }
}

/** Bound automatic suggestions more tightly than an explicit question; never lengthen on-device calls. */
internal fun suggestionBudget(cloud: Boolean, thinking: ThinkingLevel, automatic: Boolean): QueryBudget {
    if (!cloud) return QueryBudget()
    val reasoning = thinking != ThinkingLevel.OFF
    val deadline = when {
        automatic -> if (reasoning) 24_000L else 10_000L
        reasoning -> 120_000L
        else -> 30_000L
    }
    return QueryBudget.network().copy(deadlineMs = deadline, gateDeadlineMs = deadline / 2)
}
