package com.kiku.pipeline.asr

/** Onsets only, never word durations. Consume while the matching decoder result is still in memory. */
data class RecognitionPieces(val pieces: List<String>, val seconds: List<Float>) {
    internal fun partition(text: String, ends: List<Int>): List<String>? {
        if (ends.isEmpty() || !hasValidClock(ends.last())) return null
        val rows = List(ends.size) { StringBuilder() }
        var group = 0
        for ((index, raw) in pieces.withIndex()) {
            val part = raw.replace('▁', ' ')
            if (part.isEmpty()) continue
            if (part.first().isWhitespace() || part.first().code in 0x3400..0x9fff) {
                val onset = seconds[index] * RATE
                while (group < ends.lastIndex && ends[group] <= onset) group++
            }
            rows[group].append(part)
        }
        // No fuzzy alignment, no fabricated word boundaries and no transfer to a changed final.
        if (rows.joinToString("").trim() != text.trim()) return null
        return rows.map { it.toString().trim() }.takeIf { it.count(String::isNotBlank) >= 2 }
    }

    private fun hasValidClock(lastSample: Int): Boolean {
        if (pieces.isEmpty() || pieces.size != seconds.size) return false
        if (seconds.any { !it.isFinite() || it < 0f }) return false
        if (seconds.zipWithNext().any { it.first > it.second }) return false
        return seconds.last() * RATE <= lastSample + RATE * 1.5
    }

    private companion object { const val RATE = 16_000 }
}

/** A reliable clock can split a switch without losing a word to a shorter second decode. */
internal fun RecognitionPieces.handoff(mixed: LiveSegment, audio: FloatArray, cut: Int): List<LiveSegment>? {
    if (audio.size != mixed.span.sampleCount || cut !in 8_000..audio.size - 8_000) return null
    val parts = partition(mixed.text, listOf(cut, audio.size)) ?: return null
    if (parts.any { part -> part.none(Char::isLetterOrDigit) }) return null
    return parts.mapIndexed { index, text ->
        val start = if (index == 0) 0 else cut
        val end = if (index == 0) cut else audio.size
        // The new sides have not had independent VAD. Guard the join and never use these for enrolment.
        val exclusive = audio.copyOfRange(start + 960, end - 960)
        val span = mixed.span.copy(
            id = "${mixed.span.id}/turn-$index", startSample = mixed.span.startSample + start,
            endSample = mixed.span.startSample + end, voicedSamples = exclusive.size
        )
        LiveSegment(span, text, voicedAudio = exclusive, anonymousPrimary = true, decoderName = mixed.decoderName)
    }
}

/** Local activity is not cross-window speaker identity. Only guarded solo PCM enters anonymous clustering. */
private data class Region(val from: Int, val until: Int, val exclusive: Boolean)

private fun IntArray.regions(): List<Region> {
    val intervals = mutableListOf<Region>()
    var start = 0
    while (start < size) {
        var end = start + 1
        while (end < size && this[end] == this[start]) end++
        val solo = this[start].countOneBits() == 1 && end - start >= 81 // 1.5 s + both 60 ms guards
        if (!solo && intervals.lastOrNull()?.exclusive == false) {
            intervals[intervals.lastIndex] = intervals.last().copy(until = end)
        } else intervals.add(Region(start, end, solo))
        start = end
    }
    return intervals
}

/**
 * For partial collisions on turns too long for the fast 4 s separator, retain exact decoder words
 * around unresolved speech. Do not apply this to dense simultaneous speech or short separable turns.
 */
internal fun DiariZenTurns.recover(
    mixed: LiveSegment, audio: FloatArray, pieces: RecognitionPieces
): List<LiveSegment>? {
    if (audio.size <= 64_000 || mixed.span.sampleCount != audio.size) return null
    if (masks.count { it.countOneBits() > 1 } * 2 >= masks.size) return null
    val regions = masks.regions()
    if (regions.size !in 2..9 || regions.none { it.exclusive }) return null
    val ends = regions.map { it.until * 320 }.toMutableList().also { it[it.lastIndex] = audio.size }
    val text = pieces.partition(mixed.text, ends) ?: return null
    val output = regions.mapIndexedNotNull { index, region ->
        val words = text[index].takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
        val begin = region.from * 320
        val solo = if (region.exclusive) audio.copyOfRange(begin + 960, region.until * 320 - 960) else null
        val span = mixed.span.copy(
            id = "${mixed.span.id}/turn-$index",
            startSample = mixed.span.startSample + begin,
            endSample = mixed.span.startSample + ends[index],
            voicedSamples = solo?.size ?: 0
        )
        LiveSegment(span, words, voicedAudio = solo, unresolvedOverlap = solo == null,
            anonymousPrimary = solo != null, decoderName = mixed.decoderName)
    }
    return output.takeIf { turns -> turns.any { it.anonymousPrimary } }
}
