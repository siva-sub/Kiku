package com.kiku.pipeline.transcript

/**
 * Line markers for batched cleanup calls.
 *
 * One model call is about four times faster than one call per utterance, but a plain newline join lets the model
 * merge or drop lines. A bracketed marker keeps a stable key per utterance; the model may still split one
 * utterance into paragraphs inside its marker, which is acceptable, but it must not reorder or drop markers.
 */
object CleanupMarkers {

    private val marker = Regex("""\[\[(\d+)]]""")

    fun encode(lines: List<String>): String =
        lines.mapIndexed { index, line -> "[[${index + 1}]] ${line.trim()}" }.joinToString("\n")

    /** Segments in order, or null when a marker is missing, duplicated or out of order. */
    fun decode(text: String, expected: Int): List<String>? {
        if (expected <= 0) return emptyList()
        val matches = marker.findAll(text).toList()
        if (matches.size != expected) return null
        val indexes = matches.map { it.groupValues[1].toInt() }
        if (indexes != (1..expected).toList()) return null
        return matches.mapIndexed { position, match ->
            val start = match.range.last + 1
            val end = matches.getOrNull(position + 1)?.range?.first ?: text.length
            text.substring(start, end).trim()
        }
    }
}
