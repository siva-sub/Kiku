package com.kiku.pipeline.transcript

import kotlin.math.abs

/**
 * Experimental, opt-in proof of a stable meeting prefix. Use one instance serially on the owning session thread
 * for one frozen stream; snapshots must read from the same sample origin and supply raw decoder word clocks.
 * This state does not write back to the decoder or replace the finalized transcript.
 */
class StableMeetingPartial237(private val guardSamples: Long = DEFAULT_GUARD_SAMPLES) {
    init {
        require(guardSamples >= 0) { "guardSamples must be nonnegative" }
    }

    /** One literal decoder word and its half-open interval in absolute stream samples. */
    data class Word(val surface: String, val startSample: Long, val endSample: Long)

    /** All observed words in literal order, up to the exclusive read boundary. */
    data class Snapshot(val readEndSample: Long, val words: List<Word>)

    enum class RejectionReason {
        INVALID_READ_END,
        NON_INCREASING_READ_END,
        INVALID_SURFACE,
        INVALID_SPAN,
        REGRESSING_START
    }

    sealed interface PushResult {
        data class Accepted(val committed: List<Word>, val newlyCommitted: List<Word>) : PushResult
        data class Rejected(val reason: RejectionReason, val wordIndex: Int? = null) : PushResult

        /** A word in the committed prefix was revised or is absent from this snapshot. */
        data class Conflict(val wordIndex: Int, val committedWord: Word, val observedWord: Word?) : PushResult
    }

    /** The append-only prefix, retaining each word's newer clock from its original proof pair. */
    var committed: List<Word> = emptyList()
        private set

    /** The most recent accepted raw snapshot, independent of the clock values in [committed]. */
    var previousSnapshot: Snapshot? = null
        private set

    /**
     * Validates the entire input before comparing it with the prior accepted snapshot. The first push seeds proof;
     * subsequent valid pushes extend only through an uninterrupted, mature, clock-agreeing literal prefix.
     * A rejection or hard conflict leaves both the raw proof baseline and the committed prefix unchanged.
     */
    fun push(snapshot: Snapshot): PushResult {
        val previous = previousSnapshot
        val current = snapshot.copy(words = snapshot.words.frozenCopy())
        validationFailure(previous, current)?.let { return it }
        val added = if (previous == null) {
            emptyList()
        } else {
            committedConflict(previous, current)?.let { return it }
            extension(previous, current)
        }
        if (added.isNotEmpty()) {
            committed = buildList(committed.size + added.size) {
                addAll(committed)
                addAll(added)
            }
        }
        previousSnapshot = current
        return PushResult.Accepted(committed, added)
    }

    private fun validationFailure(previous: Snapshot?, current: Snapshot): PushResult.Rejected? {
        if (current.readEndSample < 0) return PushResult.Rejected(RejectionReason.INVALID_READ_END)
        if (previous != null && current.readEndSample <= previous.readEndSample) {
            return PushResult.Rejected(RejectionReason.NON_INCREASING_READ_END)
        }
        var previousStart = 0L
        for ((index, word) in current.words.withIndex()) {
            wordRejection(word, current.readEndSample, previousStart)?.let { return PushResult.Rejected(it, index) }
            previousStart = word.startSample
        }
        return null
    }

    private fun wordRejection(word: Word, readEnd: Long, previousStart: Long): RejectionReason? = when {
        word.surface.isBlank() -> RejectionReason.INVALID_SURFACE
        word.startSample < 0 || word.endSample <= word.startSample || word.endSample > readEnd ->
            RejectionReason.INVALID_SPAN
        word.startSample < previousStart -> RejectionReason.REGRESSING_START
        else -> null
    }

    private fun committedConflict(previous: Snapshot, current: Snapshot): PushResult.Conflict? {
        for ((index, frozen) in committed.withIndex()) {
            val observed = current.words.getOrNull(index)
            // Pair agreement alone could let clocks drift away from the published anchor over successive pushes.
            if (observed == null || !frozen.agreesWith(observed) || !previous.words[index].agreesWith(observed)) {
                return PushResult.Conflict(index, frozen, observed)
            }
        }
        return null
    }

    private fun extension(previous: Snapshot, current: Snapshot): List<Word> {
        val previousCutoff = previous.readEndSample - guardSamples
        val currentCutoff = current.readEndSample - guardSamples
        val limit = minOf(previous.words.size, current.words.size)
        var size = 0
        while (size < limit) {
            val old = previous.words[size]
            val recent = current.words[size]
            if (old.endSample > previousCutoff || recent.endSample > currentCutoff || !old.agreesWith(recent)) break
            size++
        }
        if (size <= committed.size) return emptyList()
        val firstNew = current.words[committed.size]
        // The newer clock is used as-is; concatenating clocks from different pairs must not regress the prefix.
        if (firstNew.startSample < (committed.lastOrNull()?.startSample ?: 0L)) return emptyList()
        return current.words.subList(committed.size, size).frozenCopy()
    }

    private fun Word.agreesWith(other: Word): Boolean = surface == other.surface &&
        abs(startSample - other.startSample) <= CLOCK_TOLERANCE_SAMPLES &&
        abs(endSample - other.endSample) <= CLOCK_TOLERANCE_SAMPLES

    private fun List<Word>.frozenCopy(): List<Word> = buildList(size) { addAll(this@frozenCopy) }

    companion object {
        const val DEFAULT_GUARD_SAMPLES = 20_480L
        const val CLOCK_TOLERANCE_SAMPLES = 3_200L
    }
}
