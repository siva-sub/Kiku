package com.kiku.ml.moonshine

import com.kiku.pipeline.asr.DiarizedLiveSegment
import java.nio.charset.StandardCharsets

/** A speaker span as the AAR exposes it: UTF-8 byte offsets and stream-relative seconds. */
data class MoonshineSpan(
    val startByte: Int,
    val endByte: Int,
    val startTime: Float,
    val duration: Float,
    val speakerId: Long
)

/**
 * Split one Moonshine line at its speaker spans.
 *
 * Moonshine reports `startChar`/`endChar` as UTF-8 byte offsets, not Kotlin character indices. A line with no
 * usable span stays one segment carrying its longest-running speaker; a line with spans becomes one segment per
 * span, which is what fixes a single line that actually contains two speakers.
 */
object MoonshineLineSplitter {

    const val SAMPLE_RATE = 16_000

    fun split(
        text: String,
        spans: List<MoonshineSpan>,
        lineStartSeconds: Float,
        lineDurationSeconds: Float
    ): List<DiarizedLiveSegment> {
        val lineStart = (lineStartSeconds * SAMPLE_RATE).toLong().coerceAtLeast(0)
        val lineCount = (lineDurationSeconds * SAMPLE_RATE).toInt().coerceAtLeast(1)
        if (spans.isEmpty()) {
            return listOf(DiarizedLiveSegment(lineStart, lineCount, text.trim(), null))
        }
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val parts = spans.mapNotNull { span ->
            if (span.duration <= 0f) return@mapNotNull null
            val from = span.startByte.coerceIn(0, bytes.size)
            val until = span.endByte.coerceIn(from, bytes.size)
            if (until <= from) return@mapNotNull null
            val piece = String(bytes.copyOfRange(from, until), StandardCharsets.UTF_8).trim()
            if (piece.isEmpty()) return@mapNotNull null
            DiarizedLiveSegment(
                startSample = (span.startTime * SAMPLE_RATE).toLong().coerceAtLeast(0),
                sampleCount = (span.duration * SAMPLE_RATE).toInt().coerceAtLeast(1),
                text = piece,
                cluster = span.speakerId
            )
        }
        if (parts.isNotEmpty()) return parts
        val dominant = spans.groupingBy { it.speakerId }.fold(0f) { total, span -> total + span.duration }
            .entries.maxByOrNull { it.value }?.key
        return listOf(DiarizedLiveSegment(lineStart, lineCount, text.trim(), dominant))
    }
}
