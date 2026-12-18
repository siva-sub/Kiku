package com.kiku.pipeline.speaker

import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint

/**
 * One diarized cluster offered for identification (ADR-0021).
 *
 * [label] is the diarizer's own structural label (`Remote(2)`), kept so an unmatched cluster keeps its
 * number. [speechMs] and [segmentCount] are the evidence that a cluster is worth matching at all.
 */
data class SpeakerCluster(
    val label: String,
    val embedding: FloatArray,
    val speechMs: Long,
    val segmentCount: Int
)

/** The matcher's answer for one cluster. Absence of a match is a result, not an error. */
sealed interface Identification {
    data class Matched(
        val person: SpeakerId,
        val name: String,
        val score: Double,
        /** Gap to the runner-up person; a small margin means "probably", which is not good enough. */
        val margin: Double
    ) : Identification

    /** Closest voices were too close together to pick one. The UI offers a disambiguation prompt. */
    data class Ambiguous(val candidates: List<Candidate>) : Identification

    /** Nothing above the floor. The cluster stays `Speaker N` and is offered for enrolment. */
    data object Unknown : Identification

    /** Too little speech to try. Never guessed. */
    data object NotEnoughSpeech : Identification
}

data class Candidate(val person: SpeakerId, val name: String, val score: Double)

/**
 * A profile and its voiceprint together, which is what matching needs: the print decides, the profile names.
 * `Voiceprint` deliberately carries no name, so a rename never rewrites stored biometrics.
 */
data class KnownSpeaker(val profile: SpeakerProfile, val print: Voiceprint) {
    val person: SpeakerId get() = profile.id
    val name: String get() = profile.displayName
}

/**
 * Speaker identification: which known person is this cluster (ADR-0021).
 *
 * Deliberately separate from [com.kiku.pipeline.diarize.DiarizationSlot], which answers "who spoke when"
 * without knowing any names. Implementations are stateless after [prepare]; matching is a whole-session batch
 * so a partially observed cluster is never named.
 */
interface SpeakerIdentifier {

    /** Deliverable id backing this matcher, matching [com.kiku.core.Deliverable.id] for the slot. */
    val modelId: String

    /**
     * Load the `SPEAKER_EMBEDDING` deliverable. At most one prepare is live at a time; after [close] the
     * identifier may be prepared again. Must complete before [embed] or [identify].
     */
    suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit)

    /** Produce a unit-normalised voiceprint for one span of 16 kHz mono audio. */
    suspend fun embed(samples: FloatArray): FloatArray

    /**
     * Match every cluster against every enrolled voiceprint.
     *
     * Returns a result for **every** input cluster, in the same order, so the caller can zip them back onto
     * utterances without tracking labels.
     */
    suspend fun identify(clusters: List<SpeakerCluster>, known: List<KnownSpeaker>): List<Identification>

    /** Build or extend a person's voiceprint from their enrolment segments. Pure function of the inputs. */
    fun enrol(person: SpeakerId, segments: List<FloatArray>, modelId: String, nowMs: Long): Voiceprint

    fun close()
}

/**
 * The matching rule, isolated so it is unit-testable without a model, a phone or an audio file.
 *
 * Two gates, both required: an absolute floor (is this person close enough at all?) and a margin over the
 * runner-up (is this person *clearly* closer than the next?). A voice that clears the floor but not the
 * margin is [Identification.Ambiguous] — the one case where the app asks instead of deciding.
 */
object SpeakerMatching {

    /** Below this nobody is ever named, whatever their enrolment said. */
    const val ABSOLUTE_FLOOR = 0.55

    data class Thresholds(
        /** Default acceptance score for a person with a tight enrolment. */
        val floor: Double = 0.62,
        /** Required gap to the runner-up at three or fewer enrolled voices. */
        val minMargin: Double = 0.06,
        /** More enrolled voices means more chances to be close: the required gap grows with the list. */
        val marginStep: Double = 0.02,
        val maxMargin: Double = 0.18,
        /** Above this but under the floor, the answer is "ambiguous", not "unknown". */
        val askFloor: Double = 0.48,
        /** Opt-in AS-norm against the enrolled cohort; off until a device calibration exists. */
        val normalize: Boolean = false,
        val zFloor: Double = 1.5,
        val zMargin: Double = 0.5,
        val minSpeechMs: Long = 1_500,
        val minSegments: Int = 2
    )

    fun match(
        cluster: SpeakerCluster,
        known: List<KnownSpeaker>,
        thresholds: Thresholds = Thresholds()
    ): Identification {
        if (cluster.speechMs < thresholds.minSpeechMs || cluster.segmentCount < thresholds.minSegments) {
            return Identification.NotEnoughSpeech
        }
        if (known.isEmpty()) return Identification.Unknown

        val scored = known
            .map { Candidate(it.person, it.name, cosine(cluster.embedding, it.print.embedding)) }
            .sortedByDescending { it.score }

        val best = scored.first()
        // A person whose own enrolment was noisy matches themselves at lower scores, so their acceptance
        // floor relaxes by their measured spread — bounded, and never below ABSOLUTE_FLOOR.
        val bestPrint = known.first { it.person == best.person }.print
        // NaN sorts above finite scores and fails every below-floor comparison, even for an impostor.
        if (!best.score.isFinite() || !bestPrint.spread.isFinite()) return Identification.Unknown
        val personFloor = (thresholds.floor - bestPrint.spread.coerceIn(0.0, 0.10))
            .coerceAtLeast(ABSOLUTE_FLOOR)
        if (best.score < personFloor) {
            return if (best.score >= thresholds.askFloor) {
                Identification.Ambiguous(scored.take(3).filter { it.score >= thresholds.askFloor })
            } else {
                Identification.Unknown
            }
        }

        val runnerUp = scored.getOrNull(1)
        val margin = if (runnerUp == null) 1.0 else best.score - runnerUp.score
        val required = (thresholds.minMargin + thresholds.marginStep * (known.size - 3).coerceAtLeast(0))
            .coerceAtMost(thresholds.maxMargin)
        if (thresholds.normalize && normalisationRejects(best, scored, thresholds)) {
            return Identification.Ambiguous(scored.take(3).filter { it.score >= personFloor })
        }
        return if (margin >= required) {
            Identification.Matched(best.person, best.name, best.score, margin)
        } else {
            Identification.Ambiguous(scored.take(3).filter { it.score >= personFloor })
        }
    }

    /** True when the opt-in normalised rule refuses the best candidate even though raw cosine passes. */
    private fun normalisationRejects(
        best: Candidate,
        scored: List<Candidate>,
        thresholds: Thresholds
    ): Boolean {
        val z = SpeakerNorm.normalise(scored.associate { it.person.value to it.score }) ?: return false
        val bestZ = z[best.person.value] ?: return false
        val runnerZ = scored.getOrNull(1)?.let { z[it.person.value] } ?: bestZ
        return bestZ < thresholds.zFloor || bestZ - runnerZ < thresholds.zMargin
    }

    /** Cosine similarity of two vectors; 0.0 when either is degenerate. Inputs need not be pre-normalised. */
    fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i]
            na += a[i].toDouble() * a[i]
            nb += b[i].toDouble() * b[i]
        }
        val denom = kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)
        return if (denom == 0.0) 0.0 else dot / denom
    }
}
