package com.kiku.app.controller

import com.kiku.core.CaptureTier
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.diarize.SpeakerSpan
import com.kiku.pipeline.speaker.OwnerMatch

/**
 * Interprets only the microphone's diarization clock. Its backend uses remote-shaped cluster tokens, which
 * must never become playback labels. For untimed decoding it may only annotate existing turns. For genuine
 * word times it supplies anonymous cluster and non-identity overlap evidence to the word splitter.
 */
internal class MicSpeakerLabels(
    diarization: List<SpeakerSpan>,
    live: List<Utterance>,
    private val owners: Map<String, OwnerMatch?>
) {
    private val liveMic = live.filter { it.isVisibleMic }
    private val liveById = liveMic.associateBy { it.id }
    private val liveClock = Clock(liveMic.map { Window(it.startMs, it.endMs, it) })
    private val clusterWindows = diarization.filter {
        it.startMs >= 0 && it.endMs > it.startMs && (it.speaker == SpeakerLabel.Them || it.speaker is SpeakerLabel.Remote)
    }
    private val diarizationClock = Clock(clusterWindows.map { Window(it.startMs, it.endMs, it.speaker) })
    private val overlap = diarization.filter {
        it.speaker == SpeakerLabel.Overlap && it.startMs >= 0 && it.endMs > it.startMs
    }
    private val overlapClock = Clock(overlap.map { Window(it.startMs, it.endMs, Unit) })
    private val anonymous = anonymousLabels()

    fun wordSplitter(): TimedMeetingTurnSplitter? {
        if (clusterWindows.isEmpty() && overlap.isEmpty()) return null
        val windows = clusterWindows.mapNotNull { span ->
            val label = anonymous[span.speaker] ?: return@mapNotNull null
            TimedMeetingTurnSplitter.SpeakerWindow(span.startMs * SAMPLES_PER_MS, span.endMs * SAMPLES_PER_MS, label)
        }
        val overlapping = overlap.map { (it.startMs * SAMPLES_PER_MS) until (it.endMs * SAMPLES_PER_MS) }
        return TimedMeetingTurnSplitter(windows, overlapping)
    }

    /** Changes only the speaker of eligible turns, without relying on the decoder's mic-stream default. */
    fun apply(lines: List<Utterance>): List<Utterance> = lines.map(::annotate)

    fun annotate(line: Utterance): Utterance =
        if (!line.isVisibleMic) line else line.copy(speaker = label(line))

    private fun label(line: Utterance): SpeakerLabel {
        val prior = liveById[line.id] ?: containingLiveLine(line)
        val strong = strongLabel(prior?.speaker, owners[prior?.id ?: line.id])
        if (strong != null) return strong
        if (line.speaker == SpeakerLabel.Overlap || overlapClock.overlapping(line.startMs, line.endMs).any {
                minOf(line.endMs, it.endMs) - maxOf(line.startMs, it.startMs) >= MIN_UNTIMED_OVERLAP_MS
            }) return SpeakerLabel.Overlap
        val cluster = clusterAt(line.startMs, line.endMs)
        return anonymous[cluster] ?: unresolved(prior?.speaker)
    }

    private fun containingLiveLine(line: Utterance): Utterance? {
        // A timed decode has new IDs. Do not transfer live identity across a boundary or into a larger sentence.
        val prior = liveClock.overlapping(line.startMs, line.endMs).singleOrNull() ?: return null
        return prior.value.takeIf { prior.startMs <= line.startMs && prior.endMs >= line.endMs }
    }

    private fun anonymousLabels(): Map<SpeakerLabel, SpeakerLabel.Local> {
        val anchored = liveMic.mapNotNull { line ->
            val label = strongLabel(line.speaker, owners[line.id]) ?: return@mapNotNull null
            if (label == SpeakerLabel.Unassigned) return@mapNotNull null
            clusterAt(line.startMs, line.endMs)?.let { it to label }
        }.groupBy({ it.first }, { it.second })
        val locals = anchored.flatMap { (cluster, labels) ->
            labels.filterIsInstance<SpeakerLabel.Local>().distinct().map { it to cluster }
        }.groupBy({ it.first }, { it.second })
        val reserved = liveMic.mapNotNull { (it.speaker as? SpeakerLabel.Local)?.n }.toSet()
        var ordinal = 1
        val result = mutableMapOf<SpeakerLabel, SpeakerLabel.Local>()
        for (cluster in clusterWindows.sortedBy { it.startMs }.map { it.speaker }.distinct()) {
            val evidence = anchored[cluster].orEmpty().distinct()
            if (evidence.isEmpty()) {
                while (ordinal in reserved) ordinal++
                result[cluster] = SpeakerLabel.Local(ordinal++)
                continue
            }
            // Reuse only a one-to-one anonymous label. A cluster cannot confer a name or owner identity on
            // another turn, nor should a recognized cluster be invented as a second anonymous person.
            val local = evidence.singleOrNull() as? SpeakerLabel.Local ?: continue
            if (locals[local]?.singleOrNull() == cluster) result[cluster] = local
        }
        return result
    }

    private fun clusterAt(startMs: Long, endMs: Long): SpeakerLabel? {
        if (overlapClock.overlapping(startMs, endMs).any()) return null
        var cluster: SpeakerLabel? = null
        var covered = 0L
        var coveredUntil = startMs
        for (window in diarizationClock.overlapping(startMs, endMs)) {
            // Neither choosing a tie-breaker nor splitting raw text is justified by these windows.
            if (cluster != null && cluster != window.value) return null
            cluster = window.value
            val start = maxOf(startMs, coveredUntil, window.startMs)
            val end = minOf(endMs, window.endMs)
            covered += (end - start).coerceAtLeast(0)
            coveredUntil = maxOf(coveredUntil, end)
        }
        return cluster?.takeIf { covered >= (endMs - startMs) * MIN_COVERAGE }
    }

    private fun strongLabel(speaker: SpeakerLabel?, owner: OwnerMatch?): SpeakerLabel? = when {
        speaker is SpeakerLabel.LocalParticipant || speaker is SpeakerLabel.Named -> speaker
        speaker == SpeakerLabel.Unassigned -> speaker
        owner is OwnerMatch.Owner || speaker == SpeakerLabel.You -> SpeakerLabel.You
        speaker is SpeakerLabel.Local -> speaker
        else -> null
    }

    private fun unresolved(speaker: SpeakerLabel?): SpeakerLabel = when (speaker) {
        SpeakerLabel.MicrophoneOther, SpeakerLabel.UncertainYou, is SpeakerLabel.Maybe -> speaker
        else -> SpeakerLabel.Unknown
    }

    private val Utterance.isVisibleMic: Boolean
        get() = stream == Stream.ME && source == UtteranceSource.ASR && !hiddenByUser && droppedReason == null

    private data class Window<T>(val startMs: Long, val endMs: Long, val value: T)

    /** Finds nearby intervals without walking the full recording again for every transcript line. */
    private class Clock<T>(windows: List<Window<T>>) {
        private val ordered = windows.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        // Prefix maxima keep older, long-running windows visible even when shorter windows ended before them.
        private val prefixEnd = LongArray(ordered.size).also { ends ->
            for (i in ordered.indices) ends[i] = maxOf(ordered[i].endMs, ends.getOrElse(i - 1) { Long.MIN_VALUE })
        }

        fun overlapping(startMs: Long, endMs: Long): Sequence<Window<T>> = sequence {
            if (endMs <= startMs) return@sequence
            var low = 0
            var high = ordered.size
            while (low < high) {
                val mid = low + (high - low) / 2
                if (prefixEnd[mid] <= startMs) low = mid + 1 else high = mid
            }
            for (i in low until ordered.size) {
                val window = ordered[i]
                if (window.startMs >= endMs) break
                if (window.endMs > startMs) yield(window)
            }
        }
    }

    companion object {
        private const val MIN_COVERAGE = 0.8
        private const val SAMPLES_PER_MS = 16L
        private const val MIN_UNTIMED_OVERLAP_MS = 100L

        fun appliesTo(tier: CaptureTier, sources: Set<Stream>): Boolean =
            tier == CaptureTier.MIC_ONLY && sources.size == 1 && Stream.ME in sources
    }
}
