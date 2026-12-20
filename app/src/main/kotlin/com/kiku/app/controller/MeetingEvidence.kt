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
        if (limit <= 0) return emptyList()
        val matches = knowledge.retrieve(query, limit, minScore).take(limit)
        val latest = turns.lastOrNull()?.displayText == query
        if (!latest && matches.isNotEmpty()) return matches

        val scored = scoreTurns(query, latest)
        val ranked = scored.filter { it.score >= minScore }.sortedByDescending { it.score }
        if (!latest) return ranked.take(limit)

        // The trigger is already in REQUEST. Preserve the best document and the preceding turn
        // before spending a slot on the trigger itself. Both turns remain independently citable.
        val recent = scored.takeLast(2).filter { it.score >= minScore }
        return (matches.take(1) + recent + matches.drop(1) + ranked).distinctBy { it.chunkId }
            .take(limit).sortedByDescending { it.score }
    }

    private fun scoreTurns(query: String, latest: Boolean): List<Evidence> {
        // A live trigger is the query, not another historical turn. Normalize recency over the
        // actual preceding turns so a short window does not discount the only prior statement.
        val historySize = if (latest) turns.lastIndex.coerceAtLeast(1) else turns.size
        val terms = terms(query)
        return turns.mapIndexed { index, turn ->
            val overlap = terms.intersect(terms(turn.displayText)).size.toDouble() / terms.size.coerceAtLeast(1)
            val recency = (index + 1).coerceAtMost(historySize).toDouble() / historySize
            Evidence(
                sourceFile = "This meeting", headerBreadcrumb = turn.stamp,
                text = turn.displayText, score = (overlap + recency) / 2, chunkId = "turn-${index + 1}"
            )
        }
    }

    private fun terms(text: String): Set<String> = text.lowercase().split(NON_WORD).filter { it.length > 2 }.toSet()

    private companion object {
        val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    }
}

/** Automatic cards expire quickly; a user-requested answer can wait for a cold native model. */
internal fun suggestionBudget(cloud: Boolean, thinking: ThinkingLevel, automatic: Boolean): QueryBudget {
    if (!cloud) {
        return if (automatic) QueryBudget(maxTokens = 96, deadlineMs = 18_000, retrievalLimit = 3,
            gateDeadlineMs = 9_000, localDecoding = true)
        else QueryBudget(deadlineMs = 45_000, retrievalLimit = 4, localDecoding = true)
    }
    val reasoning = thinking != ThinkingLevel.OFF
    val deadline = when {
        automatic -> if (reasoning) 24_000L else 10_000L
        reasoning -> 120_000L
        else -> 30_000L
    }
    val network = QueryBudget.network()
    // Leave room for the four axes and cited disagreement IDs, even with provider whitespace.
    return network.copy(deadlineMs = deadline, gateDeadlineMs = deadline / 2,
        gateMaxTokens = if (automatic) 160 else network.gateMaxTokens)
}
