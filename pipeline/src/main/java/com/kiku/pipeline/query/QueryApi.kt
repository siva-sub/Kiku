package com.kiku.pipeline.query

import com.kiku.core.Evidence
import com.kiku.core.SuggestionDecision
import com.kiku.core.Verbosity
import com.kiku.pipeline.gateway.ProviderId

/**
 * What the reader wants (ADR-0023). One contract, three intents — they differ in who started them and what
 * evidence they must carry, not in how they are transported.
 */
enum class QueryIntent {
    /** The reader asked. Bypasses the surfacing gate; still owes evidence or an admission. */
    ASK,
    /** The model challenges something just said. Must carry contradicting evidence or be downgraded. */
    PUSHBACK,
    /** The model resurfaces something said or known earlier. Always carries a transcript deep link. */
    RECALL
}

data class QueryRequest(
    val intent: QueryIntent,
    /** ASK only: the reader's words. */
    val question: String? = null,
    /** PUSHBACK only: the exact sentence being challenged, quoted from the transcript. */
    val claimUtteranceId: String? = null,
    /** Utterance ids in scope — the live window, or the whole session for an end-of-meeting question. */
    val transcriptWindow: List<String> = emptyList(),
    val verbosity: Verbosity = Verbosity.BALANCED,
    /** Milliseconds since session start; used for the timing axis and the cooldown. */
    val atMs: Long = 0L
) {
    init {
        require(intent != QueryIntent.ASK || !question.isNullOrBlank()) { "ASK needs a question" }
        require(intent != QueryIntent.PUSHBACK || claimUtteranceId != null) { "PUSHBACK needs a claim" }
    }
}

/**
 * A finished answer. [evidence] is non-empty for every intent: an answer without evidence is
 * [QueryOutcome.Insufficient], never a confident sentence.
 */
data class QueryResult(
    val text: String,
    val evidence: List<Evidence>,
    val providerId: ProviderId,
    val latencyMs: Long,
    /** ADR-0008's decision and its reason. For ASK this records that the gate was bypassed by request. */
    val gate: SuggestionDecision,
    /** Utterance ids the answer cites, for RECALL's jump-to-transcript affordance. */
    val citedUtteranceIds: List<String> = emptyList(),
    /**
     * Chunk ids the answer cites. Kept beside [evidence] because ADR-0023's contract is "every claim cites a
     * chunk id", and the `Why` line must show which passage was used rather than just that one was.
     */
    val citedChunkIds: List<String> = emptyList()
)

/** Every way a query can end. Failure is a named outcome so the UI never renders an empty card. */
sealed interface QueryOutcome {
    data class Answered(val result: QueryResult) : QueryOutcome

    /** Retrieval found passages but none answered the question. The passages are still offered. */
    data class Insufficient(val nearest: List<Evidence>, val providerId: ProviderId) : QueryOutcome

    /** Deadline missed. The card is discarded and counted; a late answer is noise (ADR-0023 budgets). */
    data class TimedOut(val deadlineMs: Long, val providerId: ProviderId) : QueryOutcome

    /** No provider for this role is ready. Carries the reason the settings screen will show. */
    data class Unavailable(val reason: String) : QueryOutcome

    /** Network provider failed and the on-device fallback also failed; both reasons are reported. */
    data class Failed(val primary: String, val fallback: String?) : QueryOutcome

    /** The surfacing gate rejected a proactive item. ASK never produces this. */
    data class Suppressed(val decision: SuggestionDecision) : QueryOutcome
}

/**
 * The engine behind every card the app shows (ADR-0023).
 *
 * Implementations own retrieval (ADR-0009), prompt construction, deadline enforcement and provider fallback.
 * They do **not** own the surfacing decision: that stays in
 * [com.kiku.pipeline.suggest.SurfacingGate], which is a pure function and therefore testable without a model.
 */
interface QueryEngine {

    /**
     * Retrieve, generate, gate and enforce the deadline in that order.
     *
     * Never throws for an expected failure — a missing model, a dead network provider or a missed deadline each
     * map to a [QueryOutcome] the UI can render with a reason.
     */
    suspend fun query(request: QueryRequest): QueryOutcome
}

/**
 * The retrieval contract the engine needs, kept narrow so the engine can be tested against a fake index.
 * Chunk shape and ranking come from ADR-0009; this interface only states what the engine may assume.
 */
interface Retriever {
    /**
     * Return at most [limit] chunks, each above [minScore], ordered best first. An empty list is a normal
     * answer, not an error — it is what produces [QueryOutcome.Insufficient] rather than a guess.
     */
    suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence>
}
