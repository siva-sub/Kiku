package com.kiku.app.controller

import com.kiku.core.FitBudget

/**
 * The aggregate fit check from ADR-0005, over every resident pack rather than one deliverable at a time.
 *
 * A pack is keyed by its catalogue id: a model shared by two owners (the notes/query pack, or the WeSpeaker
 * pack used by diarization and enrolment) is counted once. The fixed resident overhead is added once, to the
 * whole sum, exactly as [FitBudget] does for a single deliverable.
 */
internal class RuntimeLedger(private val totalMemoryBytes: Long) {
    private val budget = FitBudget(totalMemoryBytes)
    private val lock = Any()
    private val holders = linkedMapOf<String, Map<String, Long>>()

    /** Admit [packs] if the sum of every resident pack still fits; returns the named reason otherwise. */
    fun admit(key: String, packs: Map<String, Long>): String? = synchronized(lock) {
        reasonLocked(mergedLocked(packs))?.let { return it }
        holders[key] = packs
        null
    }

    /** The same sum without reserving, for a readiness message that must not change state. */
    fun reason(packs: Map<String, Long>): String? = synchronized(lock) {
        reasonLocked(mergedLocked(packs))
    }

    /** Cold preflight excludes evictable caches; actual admission still considers every owner. */
    fun coldReason(packs: Map<String, Long>): String? = reasonLocked(packs)

    fun release(key: String) {
        synchronized(lock) { holders.remove(key) }
    }

    fun residentBytes(): Long = synchronized(lock) { mergedLocked(emptyMap()).values.sum() }

    private fun reasonLocked(merged: Map<String, Long>): String? {
        val needed = merged.values.sum() + budget.overheadBytes
        if (needed <= budget.availableBytes) return null
        return "needs about ${needed / 1_000_000} MB of memory with every resident model; " +
            "the device offers ${budget.availableBytes / 1_000_000} MB (ADR-0005)"
    }

    private fun mergedLocked(extra: Map<String, Long>): Map<String, Long> = linkedMapOf<String, Long>().apply {
        holders.values.forEach(::putAll)
        putAll(extra)
    }
}
