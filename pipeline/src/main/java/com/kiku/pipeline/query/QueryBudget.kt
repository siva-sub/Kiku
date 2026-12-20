package com.kiku.pipeline.query

/**
 * The measured budgets from ADR-0023. A deadline is a product constraint: a pushback that arrives twenty seconds
 * after the moment is noise, so the engine discards it and counts the miss rather than showing it late.
 */
data class QueryBudget(
    val maxTokens: Int = 160,
    val deadlineMs: Long = 6_000,
    val retrievalLimit: Int = 5,
    /** Minimum fused retrieval score that counts as evidence at all (ADR-0008's retrieval floor). */
    val minimumEvidenceScore: Double = 0.35,
    val gateMaxTokens: Int = 80,
    val gateDeadlineMs: Long = 2_000,
    val localDecoding: Boolean = false
) {
    init {
        require(maxTokens > 0) { "maxTokens must be positive" }
        require(deadlineMs > 0) { "deadlineMs must be positive" }
        require(retrievalLimit > 0) { "retrievalLimit must be positive" }
        require(minimumEvidenceScore in 0.0..1.0) { "minimumEvidenceScore must be 0..1" }
    }

    companion object {
        // ADR-0023 budget table, checked 2026-10-25: on-device 0.8B 120 tok / 6 s on a flagship.
        fun onDeviceFlagship(): QueryBudget = QueryBudget(maxTokens = 120, deadlineMs = 6_000)

        // ADR-0023: mid-range on-device 80 tok / 10 s; a partial answer is never a truncated sentence.
        fun onDeviceMidRange(): QueryBudget = QueryBudget(maxTokens = 80, deadlineMs = 10_000)

        // ADR-0023: network 200 tok / 8 s, with the on-device fallback stated if it fails (ADR-0022).
        fun network(): QueryBudget = QueryBudget(maxTokens = 200, deadlineMs = 8_000)
    }
}

/** Counters for tuning verbosity from data (ADR-0023). Late answers are discarded and counted, never shown. */
data class QueryMetrics(
    val answered: Long = 0,
    val insufficient: Long = 0,
    val timedOut: Long = 0,
    val unavailable: Long = 0,
    val failed: Long = 0,
    val suppressed: Long = 0,
    val lateDiscarded: Long = 0,
    val rejectedOutput: Long = 0
)
