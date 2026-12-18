package com.kiku.pipeline.diarize

import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.speaker.OwnerMatch

/**
 * Maps diarizer cluster indices to the transcript's structural labels by **arrival order**.
 *
 * The first cluster a session hears is `Them`; the next is `Speaker 2`. The mapping depends only on first
 * appearance, never on the current cluster count — the bug OpenOats documents in
 * `DiarizationManager.speaker(forDiarizerIndex:)`, where a count-dependent rule split one participant across
 * two labels (ADR-0006).
 */
object ArrivalOrderLabels {

    /** [rawSpeakerIndicesInTimeOrder] is every diarizer segment's cluster index, sorted by start time. */
    fun assign(rawSpeakerIndicesInTimeOrder: List<Int>): Map<Int, SpeakerLabel> {
        val labels = LinkedHashMap<Int, SpeakerLabel>()
        for (raw in rawSpeakerIndicesInTimeOrder) {
            if (!labels.containsKey(raw)) {
                labels[raw] = SpeakerLabel.forCluster(labels.size)
            }
        }
        return labels
    }
}

/**
 * The owner's mic voiceprint outcome, with uncertainty preserved rather than flattened.
 *
 * [label] is what the transcript can store today; [uncertain] is what the UI must show as `You?` (ADR-0026).
 * A caller that ignores [uncertain] is choosing to claim more than the anchor found.
 */
data class MicAttribution(val label: SpeakerLabel, val match: OwnerMatch) {
    val uncertain: Boolean get() = match is OwnerMatch.Uncertain
}

/**
 * Assigns structural speaker labels from VAD and diarization spans. Pure arithmetic, so the one rule that
 * matters — maximum time overlap, never proximity or cluster count — is unit tested.
 */
object SpeakerAttribution {

    fun labelFor(
        span: SpeechSpan,
        diarization: List<SpeakerSpan>,
        fallback: SpeakerLabel = SpeakerLabel.Them
    ): SpeakerLabel {
        val start = span.startMs
        val end = span.endMs
        var best: SpeakerSpan? = null
        var bestOverlap = 0L
        for (candidate in diarization) {
            val overlap = overlapMs(start, end, candidate.startMs, candidate.endMs)
            if (overlap > bestOverlap) {
                best = candidate
                bestOverlap = overlap
            }
        }
        return best?.speaker ?: fallback
    }

    fun labelsFor(
        spans: List<SpeechSpan>,
        diarization: List<SpeakerSpan>,
        fallback: (SpeechSpan) -> SpeakerLabel = { SpeakerLabel.Them }
    ): List<SpeakerLabel> = spans.map { labelFor(it, diarization, fallback(it)) }

    /**
     * The mic stream's fallback mapping before full mic diarization exists. `OWNER` becomes `You`, a confident
     * mismatch becomes the first participant, and `UNCERTAIN` stays `You` **with [MicAttribution.uncertain]
     * set** so no caller can silently present a guess as a fact.
     */
    fun attributeMic(
        match: OwnerMatch,
        firstParticipant: SpeakerLabel = SpeakerLabel.Remote(2)
    ): MicAttribution = when (match) {
        is OwnerMatch.Owner -> MicAttribution(SpeakerLabel.You, match)
        is OwnerMatch.NotOwner -> MicAttribution(firstParticipant, match)
        is OwnerMatch.Uncertain -> MicAttribution(SpeakerLabel.You, match)
    }

    private fun overlapMs(aStart: Long, aEnd: Long, bStart: Long, bEnd: Long): Long {
        val start = maxOf(aStart, bStart)
        val end = minOf(aEnd, bEnd)
        return (end - start).coerceAtLeast(0)
    }
}
