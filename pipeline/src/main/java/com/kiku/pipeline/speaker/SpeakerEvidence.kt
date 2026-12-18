package com.kiku.pipeline.speaker

/**
 * How much speech is enough to put a name on a voice (ADR-0021, revised by the speaker-identity work).
 *
 * Two thresholds, not one: a long-enough cluster may be named, a shorter one may only be offered for
 * confirmation, and anything below [ASKING_MS] keeps its anonymous `Speaker n` label. Naming a 2 s backchannel
 * with a 0.7 cosine is how the old pipeline produced confident wrong names; the gate is the cheapest fix.
 */
object SpeakerEvidence {

    /** Evidence for writing a name into the transcript. */
    const val NAMING_MS: Long = 6_000

    /** Evidence for offering a "is this Ana?" confirmation. */
    const val ASKING_MS: Long = 2_000

    /** Two separate segments, so one long turn cannot pass on length alone. */
    const val MIN_SEGMENTS: Int = 2

    enum class Confidence { NAMING, ASKING, INSUFFICIENT }

    fun confidence(speechMs: Long, segments: Int): Confidence = when {
        segments < MIN_SEGMENTS || speechMs < ASKING_MS -> Confidence.INSUFFICIENT
        speechMs >= NAMING_MS -> Confidence.NAMING
        else -> Confidence.ASKING
    }
}
