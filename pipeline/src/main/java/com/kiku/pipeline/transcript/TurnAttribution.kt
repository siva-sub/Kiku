package com.kiku.pipeline.transcript

/** One diarized speaker turn in absolute session milliseconds; [speaker] is the diarizer's local index. */
data class DiarizationTurn(val speaker: Int, val startMs: Long, val endMs: Long) {
    init {
        require(startMs >= 0) { "a turn cannot start before the session: $startMs" }
        require(endMs >= startMs) { "a turn cannot end before it starts: $startMs..$endMs" }
    }
}

/** What a sentence belongs to, and what else is talking over it. */
data class SentenceSpeaker(
    val sentence: TranscriptSentence,
    val speaker: Int?,
    val overlapping: List<Int>,
    val overlapMs: Long,
    val coverage: Double
) {
    val labelled: Boolean get() = speaker != null
}

/**
 * Attributes finished sentences to diarization turns by time overlap (ADR-0031).
 *
 * The old workflow labelled each VAD span with whichever speaker overlapped it longest, then fell back to
 * `Them` when nothing overlapped. Two things were wrong with that: a span is a decoder artefact, so a short
 * span at a turn boundary flipped labels; and the fallback made "no evidence" look exactly like "the first
 * remote voice", which is what produced the churn readers saw.
 *
 * Here the unit is the sentence, the evidence is overlap in milliseconds, and "no evidence" is [speaker]
 * null — never an invented label. Overlapping speech keeps the primary speaker and lists the others, so the
 * UI can show that two people talked at once instead of silently picking one.
 */
object TurnAttribution {

    data class Rules(
        /** Below this much overlap a turn is noise, not evidence. */
        val minOverlapMs: Long = 300,
        /** A sentence must be covered by this fraction of its own length to be labelled at all. */
        val minCoverage: Double = 0.25,
        /** Another speaker is reported as overlapping at or above this much overlap. */
        val keepOverlapMs: Long = 300
    )

    fun attribute(
        sentences: List<TranscriptSentence>,
        turns: List<DiarizationTurn>,
        rules: Rules = Rules()
    ): List<SentenceSpeaker> {
        val ordered = turns.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        return sentences.map { sentence -> attributeOne(sentence, ordered, rules) }
    }

    private fun attributeOne(
        sentence: TranscriptSentence,
        turns: List<DiarizationTurn>,
        rules: Rules
    ): SentenceSpeaker {
        if (turns.isEmpty()) return SentenceSpeaker(sentence, null, emptyList(), 0, 0.0)
        val overlaps = overlapBySpeaker(sentence, turns)
        if (overlaps.isEmpty()) return SentenceSpeaker(sentence, null, emptyList(), 0, 0.0)

        val sentenceMs = (sentence.endMs - sentence.startMs).coerceAtLeast(1)
        // Stable sort: equal overlaps keep the order the turns appeared in, and turns arrive sorted by start,
        // so a tie goes to the speaker whose turn started first.
        val ranked = overlaps.entries.sortedByDescending { it.value }
        val best = ranked.first()
        val coverage = (best.value.toDouble() / sentenceMs).coerceAtMost(1.0)
        val labelled = best.value >= rules.minOverlapMs && coverage >= rules.minCoverage
        val overlapping = ranked.drop(1)
            .filter { it.value >= rules.keepOverlapMs }
            .map { it.key }
        return SentenceSpeaker(
            sentence = sentence,
            speaker = if (labelled) best.key else null,
            overlapping = overlapping,
            overlapMs = best.value,
            coverage = coverage
        )
    }

    private fun overlapBySpeaker(
        sentence: TranscriptSentence,
        turns: List<DiarizationTurn>
    ): Map<Int, Long> {
        val overlaps = linkedMapOf<Int, Long>()
        for (turn in turns) {
            val start = maxOf(sentence.startMs, turn.startMs)
            val end = minOf(sentence.endMs, turn.endMs)
            if (end <= start) continue
            overlaps[turn.speaker] = (overlaps[turn.speaker] ?: 0L) + (end - start)
        }
        return overlaps
    }

}

/**
 * A diarizer that can be asked for raw turns of an audio block, not just per-span labels.
 *
 * The optional Who engine implements this so Kiku can diarize a long meeting in bounded chunks and merge the
 * chunks by voice (CrossChunkSpeakers) without holding an hour of audio in one array.
 */
interface TurnDiarizer {
    suspend fun turns(samples: FloatArray): List<DiarizationTurn>
}
