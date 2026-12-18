package com.kiku.pipeline.diarize

/**
 * Frame-based diarization scoring for the model bake-off (ADR-0031): misses, false alarms and speaker
 * confusion against a reference, with a greedily matched speaker map.
 *
 * The number is not a published-benchmark DER — it has no collar and no overlap handling, and the mapping is
 * greedy, not Hungarian. It exists so two candidate diarizers can be compared on the same meeting audio with
 * the same scorer, which is what the bake-off needs; a vendor's DER and this number are not comparable.
 */
object DiarizationScore {

    /** One labelled span; [speaker] must be stable within a list. */
    data class Turn(val speaker: String, val startMs: Long, val endMs: Long)

    data class Report(
        val der: Double,
        val missRate: Double,
        val falseAlarmRate: Double,
        val confusionRate: Double,
        val frames: Int,
        val mapping: Map<String, String>
    )

    fun score(reference: List<Turn>, predicted: List<Turn>, frameMs: Long = 10): Report {
        require(frameMs > 0) { "frameMs must be positive" }
        val end = maxOf(reference.maxOfOrNull { it.endMs } ?: 0L, predicted.maxOfOrNull { it.endMs } ?: 0L)
        val frames = (end / frameMs).toInt()
        if (frames == 0) return Report(0.0, 0.0, 0.0, 0.0, 0, emptyMap())
        val refAt = labels(reference, frames, frameMs)
        val predAt = labels(predicted, frames, frameMs)
        val mapping = speakerMapping(refAt, predAt)
        val errors = errors(refAt, predAt, mapping)
        if (errors.scored == 0) return Report(0.0, 0.0, 0.0, 0.0, frames, mapping)
        return Report(
            der = errors.total.toDouble() / errors.scored,
            missRate = errors.miss.toDouble() / errors.scored,
            falseAlarmRate = errors.falseAlarm.toDouble() / errors.scored,
            confusionRate = errors.confusion.toDouble() / errors.scored,
            frames = frames,
            mapping = mapping
        )
    }

    private class Errors(val miss: Int, val falseAlarm: Int, val confusion: Int, val scored: Int) {
        val total: Int get() = miss + falseAlarm + confusion
    }

    private fun errors(refAt: Array<String?>, predAt: Array<String?>, mapping: Map<String, String>): Errors {
        var miss = 0
        var falseAlarm = 0
        var confusion = 0
        var scored = 0
        for (frame in refAt.indices) {
            val ref = refAt[frame]
            val pred = predAt[frame]
            if (ref != null || pred != null) {
                scored++
                if (ref != null && pred == null) miss++
                if (ref == null && pred != null) falseAlarm++
                if (ref != null && pred != null && mapping[pred] != ref) confusion++
            }
        }
        return Errors(miss, falseAlarm, confusion, scored)
    }

    /** Each frame's sole speaker, or null when nobody or several people are active (both unscored here). */
    private fun labels(turns: List<Turn>, frames: Int, frameMs: Long): Array<String?> =
        arrayOfNulls<String?>(frames).also { out ->
            for (turn in turns) {
                val from = (turn.startMs / frameMs).toInt().coerceIn(0, frames)
                val until = (turn.endMs / frameMs).toInt().coerceIn(0, frames)
                for (frame in from until until) {
                    out[frame] = if (out[frame] == null) turn.speaker else OVERLAP
                }
            }
        }

    /** Greedy one-to-one map from predicted speakers to reference speakers, by co-occurring frames. */
    private fun speakerMapping(refAt: Array<String?>, predAt: Array<String?>): Map<String, String> {
        val overlap = linkedMapOf<Pair<String, String>, Int>()
        for (frame in refAt.indices) {
            val ref = refAt[frame]
            val pred = predAt[frame]
            if (ref != null && pred != null) {
                if (ref != OVERLAP && pred != OVERLAP) {
                    overlap[pred to ref] = (overlap[pred to ref] ?: 0) + 1
                }
            }
        }
        val mapping = linkedMapOf<String, String>()
        val used = mutableSetOf<String>()
        for ((pair, count) in overlap.entries.sortedByDescending { it.value }) {
            val (pred, ref) = pair
            if (count > 0 && pred !in mapping && ref !in used) {
                mapping[pred] = ref
                used += ref
            }
        }
        return mapping
    }

    private const val OVERLAP = "\u0000overlap"
}
