package com.kiku.pipeline.speaker

import com.kiku.core.Voiceprint

/**
 * Whether a segment was spoken by the device's owner (ADR-0026).
 *
 * The microphone is a position in the room, not a person, so "this came from `Stream.ME`" is not an answer to
 * "who said it". Resolution is by voiceprint against the owner's enrolled print, with an explicit band in the
 * middle where the app refuses to guess.
 */
sealed interface OwnerMatch {
    data class Owner(val score: Double) : OwnerMatch

    /** Confidently someone else — the segment belongs to a participant, not to the owner. */
    data class NotOwner(val score: Double) : OwnerMatch

    /** In the band between the two thresholds. Rendered as `You?`, never silently named. */
    data class Uncertain(val score: Double) : OwnerMatch
}

/** How much of a span the owner actually spoke, used to decide whether the mic needs diarizing (ADR-0026). */
data class OwnerCoverage(
    val ownerMs: Long,
    val otherMs: Long,
    val uncertainMs: Long
) {
    val totalMs: Long get() = ownerMs + otherMs + uncertainMs
    val ownerRatio: Double get() = if (totalMs <= 0) 0.0 else ownerMs.toDouble() / totalMs
    val otherRatio: Double get() = if (totalMs <= 0) 0.0 else otherMs.toDouble() / totalMs

    /**
     * Diarize the microphone too when a meaningful amount of the mic stream is confidently **not** the owner.
     * Bounded work: below the floor, ADR-0002's "mic = you" assumption is good enough and is labelled as such.
     */
    fun needsMicDiarization(minOtherRatio: Double = 0.25, minSpeechMs: Long = 20_000): Boolean =
        totalMs >= minSpeechMs && otherRatio >= minOtherRatio
}

/** The three speaker-label modes, borrowed from the model Teams exposes to admins (ADR-0026). */
enum class SpeakerLabelMode {
    /** No speaker labels at all. */
    OFF,

    /** `You`, `Speaker 2`, `Speaker 3` — diarization without identity. The default. */
    DISTINGUISH,

    /** Names, which require enrolment. Only offered after the reader has seen the labels. */
    ATTRIBUTE
}

/**
 * Resolves owner identity from voiceprints. Pure matching against a stored print, so it is testable without a
 * model, a phone or an audio file.
 */
interface OwnerAnchor {

    /** False when the owner never enrolled; callers must then fall back to `mic = You` and say so (ADR-0002). */
    val isEnrolled: Boolean

    fun match(segmentEmbedding: FloatArray): OwnerMatch
}

/**
 * The default implementation: cosine distance against one owner print, with a band of uncertainty in the middle.
 *
 * Two thresholds, not one, because the failure modes are asymmetric: calling someone else `You` corrupts every
 * note and every suggestion's perspective, while saying `You?` merely asks a question.
 */
class VoiceprintOwnerAnchor(
    private val ownerPrint: Voiceprint?,
    private val thresholds: Thresholds = Thresholds()
) : OwnerAnchor {

    data class Thresholds(
        /** At or above this, the segment is the owner. */
        val ownerAtLeast: Double = 0.64,
        /** Below this, it is confidently someone else. Between the two is [OwnerMatch.Uncertain]. */
        val notOwnerBelow: Double = 0.46
    )

    override val isEnrolled: Boolean get() = ownerPrint != null

    override fun match(segmentEmbedding: FloatArray): OwnerMatch {
        val print = ownerPrint ?: return OwnerMatch.Uncertain(0.0)
        val score = SpeakerMatching.cosine(segmentEmbedding, print.embedding)
        return when {
            score >= thresholds.ownerAtLeast -> OwnerMatch.Owner(score)
            score < thresholds.notOwnerBelow -> OwnerMatch.NotOwner(score)
            else -> OwnerMatch.Uncertain(score)
        }
    }

    /** Fold per-segment matches into the coverage that decides mic diarization. */
    fun coverage(spans: List<Pair<Long, OwnerMatch>>): OwnerCoverage {
        var owner = 0L
        var other = 0L
        var uncertain = 0L
        spans.forEach { (durationMs, match) ->
            when (match) {
                is OwnerMatch.Owner -> owner += durationMs
                is OwnerMatch.NotOwner -> other += durationMs
                is OwnerMatch.Uncertain -> uncertain += durationMs
            }
        }
        return OwnerCoverage(owner, other, uncertain)
    }
}
