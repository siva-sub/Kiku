package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.transcript.DecodeWindows

/** Keeps live speech unless a usable final result demonstrably replaces it. */
internal object LiveFinalCoverage146 {
    enum class Evidence { SPAN, TIMED }

    data class Batch(val lines: List<Utterance>, val evidence: Map<String, Evidence>)

    /** Judge timed coverage before restoring raw display text; playback can be kept out of coverage entirely. */
    fun timedBatch(
        lines: List<Utterance>,
        spans: List<SpeechSpan>,
        windowOnlyIds: Set<String>,
        allowPlaybackSupersession: Boolean = true
    ): Batch {
        val eligibleSpans = spans.filter { allowPlaybackSupersession || it.stream != Stream.THEM }
        val windows = eligibleSpans.groupBy { it.stream }.mapValues { (_, streamSpans) ->
            DecodeWindows.group(streamSpans.map { DecodeWindows.Span(it.startSample, it.endSample) })
        }
        val evidence = buildMap {
            for (line in lines) {
                if (line.id in windowOnlyIds || line.partialRawWordTimings != null ||
                    !line.hasInterval() || line.displayText.isBlank()) continue
                val streamWindows = windows[line.stream] ?: continue
                val index = streamWindows.containingStart(line.startMs) { it.startMs }
                val window = streamWindows.getOrNull(index) ?: continue
                // Sentence segmentation can join words across decode windows without evidence for the gap.
                if (line.endMs <= window.endSample / SAMPLES_PER_MS) put(line.id, Evidence.TIMED)
            }
        }
        return Batch(lines.map { if (it.cleaned?.isBlank() == true) it.copy(cleaned = null) else it }, evidence)
    }

    /** [append] returns true only after a durable write. No explicit supersession is written on final append failure. */
    fun persist(
        live: Map<String, Utterance>,
        final: List<Utterance>,
        evidence: Map<String, Evidence>,
        append: (Utterance) -> Boolean
    ) {
        val duplicateIds = final.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys
        val saved = final.filter { line ->
            line.id !in duplicateIds && line.text.isNotBlank() && line.displayText.isNotBlank() &&
                canAppend(line, live[line.id], evidence[line.id])
        }
        for (line in saved) check(append(line)) { "Could not save the final transcript" }

        val replacedIds = saved.mapTo(mutableSetOf()) { it.id }
        val coverage = saved.filter {
            evidence[it.id] == Evidence.TIMED && it.partialRawWordTimings == null && it.isUsable() && it.hasInterval()
        }
            .groupBy { Timeline(it.sessionId, it.stream) }
            .mapValues { (_, lines) -> mergeIntervals(lines) }
        for (line in live.values) {
            if (line.id in replacedIds || !line.canSupersede() || !line.hasInterval()) continue
            val intervals = coverage[Timeline(line.sessionId, line.stream)] ?: continue
            val index = intervals.containingStart(line.startMs) { it.startMs }
            if (index >= 0 && intervals[index].endMs >= line.endMs) {
                check(append(line.copy(droppedReason = "superseded by the accurate pass"))) {
                    "Could not save transcript supersession"
                }
            }
        }
    }

    /** A Heard with an existing key would overwrite the live projection, even without a drop marker. */
    private fun canAppend(line: Utterance, live: Utterance?, evidence: Evidence?): Boolean = live == null ||
        (evidence == Evidence.SPAN && line.partialRawWordTimings == null && line.isUsable() && live.canSupersede() &&
            live.stream == line.stream && live.sessionId == line.sessionId)

    private fun Utterance.canSupersede(): Boolean =
        source == UtteranceSource.ASR && droppedReason == null && !hiddenByUser && correctedText == null

    private fun Utterance.isUsable(): Boolean = droppedReason == null && !hiddenByUser

    private fun Utterance.hasInterval(): Boolean = startMs >= 0 && endMs > startMs

    private data class Timeline(val sessionId: String, val stream: Stream)
    private data class Interval(val startMs: Long, val endMs: Long)

    private fun mergeIntervals(lines: List<Utterance>): List<Interval> = buildList {
        for (line in lines.sortedBy { it.startMs }) {
            val previous = lastOrNull()
            when {
                previous == null || line.startMs > previous.endMs -> add(Interval(line.startMs, line.endMs))
                line.endMs > previous.endMs -> set(lastIndex, previous.copy(endMs = line.endMs))
            }
        }
    }

    private inline fun <T> List<T>.containingStart(startMs: Long, crossinline start: (T) -> Long): Int {
        val index = binarySearch { start(it).compareTo(startMs) }
        return if (index >= 0) index else -index - 2
    }

    private const val SAMPLES_PER_MS = 16L
}
