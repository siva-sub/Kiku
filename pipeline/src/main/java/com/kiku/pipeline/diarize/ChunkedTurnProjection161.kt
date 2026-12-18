package com.kiku.pipeline.diarize

import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.transcript.DiarizationTurn
import com.kiku.pipeline.transcript.TurnDiarizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Projects independently numbered Who chunks onto the authoritative 16 kHz playback clock. */
object ChunkedTurnProjection161 {
    /**
     * Return only VAD-clipped turns: simultaneous distinct locals become overlap before linking, and
     * an exclusive local without a valid link stays unknown. Gaps do not acquire a speaker.
     *
     * Runs on the caller's finalization coroutine. Retains turn metadata and at most one embedding
     * per local per chunk, not PCM from prior chunks. [embed] may return null when evidence is unavailable.
     */
    suspend fun project(
        source: AudioSource,
        speech: List<LongRange>,
        chunkSampleCount: Int,
        diarizer: TurnDiarizer,
        embed: (suspend (FloatArray) -> FloatArray?)? = null
    ): List<SpeakerSpan> {
        require(chunkSampleCount > 0)
        val sampleCount = source.sampleCount
        val vad = speechUnion(speech, sampleCount)
        if (vad.isEmpty()) return emptyList()
        val chunks = mutableListOf<Pair<Int, List<Slice>>>()
        val speakers = mutableListOf<CrossChunkSpeakers.ChunkSpeaker>()
        var start = 0L
        var index = 0
        while (start < sampleCount) {
            currentCoroutineContext().ensureActive()
            val count = minOf(chunkSampleCount.toLong(), sampleCount - start).toInt()
            val pcm = source.read(start, count)
            require(pcm.size <= count)
            val chunk = clipChunk(index, start, pcm.size, vad, diarizer.turns(pcm))
            if (chunk.slices.isNotEmpty()) chunks += index to chunk.slices
            if (embed != null) speakers += embedChunk(chunk, start, pcm, embed)
            start += count
            index++
        }
        val links = CrossChunkSpeakers.merge(speakers)
        return buildList {
            for ((index, slices) in chunks) {
                for (slice in slices) {
                    // SpeakerSpan is integer milliseconds. Keep only whole milliseconds inside the evidence.
                    val startMs = ceilMilliseconds(slice.start)
                    val endMs = slice.end / SAMPLES_PER_MS
                    if (endMs <= startMs) continue
                    val label = if (slice.local == null) SpeakerLabel.Overlap else linked(links[index to slice.local])
                    add(SpeakerSpan(startMs, endMs, label))
                }
            }
        }
    }

    private data class Interval(val start: Long, val end: Long)
    private data class Edge(val at: Long, val local: Int?, val delta: Int)
    private data class Slice(val start: Long, val end: Long, val local: Int?)
    private data class Chunk(val index: Int, val slices: List<Slice>, val firstSpeech: Map<Int, Long>)

    private fun speechUnion(speech: List<LongRange>, sampleCount: Long): List<Interval> {
        if (sampleCount <= 0L) return emptyList()
        val ordered = speech.mapNotNull { range ->
            val first = maxOf(0L, range.first)
            val last = minOf(sampleCount - 1, range.last)
            if (first <= last) Interval(first, last + 1) else null
        }.sortedBy { it.start }
        val union = mutableListOf<Interval>()
        for (interval in ordered) {
            val previous = union.lastOrNull()
            if (previous != null && previous.end >= interval.start) {
                union[union.lastIndex] = previous.copy(end = maxOf(previous.end, interval.end))
            } else {
                union += interval
            }
        }
        return union
    }

    private fun clipChunk(index: Int, start: Long, count: Int, vad: List<Interval>, turns: List<DiarizationTurn>): Chunk {
        val active = mutableMapOf<Int, Int>()
        val firstSpeech = mutableMapOf<Int, Long>()
        val slices = mutableListOf<Slice>()
        var inSpeech = false
        var from = start
        for (edge in edges(start, count, vad, turns)) {
            if (edge.at > from && inSpeech && active.isNotEmpty()) {
                active.keys.forEach { firstSpeech.putIfAbsent(it, from) }
                val local = active.keys.singleOrNull()
                val last = slices.lastOrNull()
                if (last != null && last.end == from && last.local == local) {
                    slices[slices.lastIndex] = last.copy(end = edge.at)
                } else {
                    slices += Slice(from, edge.at, local)
                }
            }
            val local = edge.local
            if (local == null) {
                inSpeech = edge.delta > 0
            } else {
                val countNow = (active[local] ?: 0) + edge.delta
                if (countNow == 0) active.remove(local) else active[local] = countNow
            }
            from = edge.at
        }
        return Chunk(index, slices, firstSpeech)
    }

    private fun edges(start: Long, count: Int, vad: List<Interval>, turns: List<DiarizationTurn>): List<Edge> {
        if (count <= 0 || turns.isEmpty()) return emptyList()
        val end = start + count
        val firstSpeech = -1 - vad.binarySearch { if (it.end <= start) -1 else 1 }
        val edges = mutableListOf<Edge>()
        for (index in firstSpeech until vad.size) {
            val interval = vad[index]
            if (interval.start >= end) break
            edges += Edge(maxOf(start, interval.start), null, 1)
            edges += Edge(minOf(end, interval.end), null, -1)
        }
        if (edges.isEmpty()) return emptyList()
        for (turn in turns) {
            val from = relativeSample(turn.startMs, count)
            val until = relativeSample(turn.endMs, count)
            if (from >= until) continue
            edges += Edge(start + from, turn.speaker, 1)
            edges += Edge(start + until, turn.speaker, -1)
        }
        return edges.sortedBy { it.at }
    }

    private suspend fun embedChunk(
        chunk: Chunk,
        offset: Long,
        pcm: FloatArray,
        embed: suspend (FloatArray) -> FloatArray?
    ): List<CrossChunkSpeakers.ChunkSpeaker> {
        // One clean window per local caps inference and excludes mixed evidence from the cluster link.
        val longest = mutableMapOf<Int, Slice>()
        for (slice in chunk.slices) {
            val local = slice.local ?: continue
            val current = longest[local]
            if (current == null || slice.end - slice.start > current.end - current.start) longest[local] = slice
        }
        val speakers = mutableListOf<CrossChunkSpeakers.ChunkSpeaker>()
        for ((local, slice) in longest) {
            val window = TurnEmbeddingWindow.forTurn(slice.start - offset, slice.end - offset) ?: continue
            currentCoroutineContext().ensureActive()
            val vector = embed(pcm.copyOfRange(window.first.toInt(), (window.last + 1).toInt())) ?: continue
            speakers += CrossChunkSpeakers.ChunkSpeaker(
                chunk.index, local, listOf(vector), chunk.firstSpeech.getValue(local) / SAMPLES_PER_MS
            )
        }
        return speakers
    }

    private fun ceilMilliseconds(sample: Long): Long =
        sample / SAMPLES_PER_MS + if (sample % SAMPLES_PER_MS == 0L) 0 else 1

    private fun relativeSample(ms: Long, count: Int): Long =
        minOf(count.toLong(), minOf(ms, ceilMilliseconds(count.toLong())) * SAMPLES_PER_MS)

    private fun linked(global: Int?): SpeakerLabel =
        if (global == null || global < 0 || global == Int.MAX_VALUE) SpeakerLabel.Unknown
        else SpeakerLabel.forCluster(global)

    private const val SAMPLES_PER_MS = 16L
}
