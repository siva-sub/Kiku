package com.kiku.app.controller

import com.kiku.app.audio.AudioCopies
import com.kiku.app.audio.AudioVersion
import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.cleanup.EchoAudioGate
import com.kiku.pipeline.cleanup.EchoFilter
import java.io.File
import java.io.IOException

/** Match separated tracks on both routed inputs, including the unpadded half-second reply at stop. */
internal fun minimumVoicedSamples(routed: Boolean): Int =
    if (routed) VadSegmenter.SAMPLE_RATE_HZ / 2 else VadSegmenter.MIN_SPEECH_SAMPLES

/** Local replay only. Never fold a quiet microphone into loud playback when the original tapes survive. */
internal fun retainedChannels(
    directory: File, tier: CaptureTier, original: File = File(directory, "meeting.m4a"),
    version: AudioVersion? = null
): Map<Stream, AudioSource>? {
    try {
        AudioCopies(original).processedChannels(version)?.let { return it }
    } catch (failure: java.io.IOException) {
        // Only implicit capture-policy replay can fall back to the original without asking again.
        if (version != null) throw failure
    }
    val folder = directory.canonicalFile
    val mic = File(folder, "me.pcm")
    if (tier == CaptureTier.MIC_ONLY) {
        if (version != AudioVersion.ORIGINAL || !mic.completeTape()) return null
        return mapOf(Stream.ME to TapeAudioSource(mic))
    }
    val playback = File(folder, "them.pcm")
    if (!mic.completeTape() || !playback.completeTape()) return null
    return linkedMapOf(Stream.THEM to TapeAudioSource(playback), Stream.ME to TapeAudioSource(mic))
}

private fun File.completeTape() = isFile && canRead() && canonicalFile == this && length() > 0 && length() % 2 == 0L

internal const val PLAYBACK_ECHO = "echo: microphone dominated by the playback reference"

/** One speech worker, one session. Keep only IDs while waiting for the other decoder, never its PCM. */
internal class PlaybackEchoes {
    private val gate = EchoAudioGate()
    private val candidates = mutableSetOf<String>()
    private val protected = mutableSetOf<String>()

    fun canCompareWords(id: String): Boolean = id !in protected

    fun isPlaybackCopy(
        segment: LiveSegment, sources: Map<Stream, AudioSource>, heard: Collection<Utterance>
    ): Boolean {
        val span = segment.span
        if (span.stream != Stream.ME) return false
        // A mixed tape and the same phrase elsewhere cannot disprove an isolated second voice.
        if (segment.sourceIndex != null || segment.unresolvedOverlap || segment.anonymousPrimary) {
            protected += span.id
            return false
        }
        if (!matchesTapes(sources, span.startSample, span.sampleCount)) return false
        candidates += span.id
        return heard.any { EchoFilter.confirmsCopy(segment.text, span.startMs, span.endMs, it) }
    }

    /** A possible playback leak is not voice-enrolment evidence, even before playback text arrives. */
    fun isCandidate(id: String): Boolean = id in candidates

    fun confirmedBy(mic: Utterance, playback: Utterance): Boolean =
        mic.stream == Stream.ME && isCandidate(mic.id) &&
            EchoFilter.confirmsCopy(mic.text, mic.startMs, mic.endMs, playback)

    /** A timed final can split a live span. Check the new bounds against the decoded playback. */
    fun markFinal(line: Utterance, sources: Map<Stream, AudioSource>, decoded: Collection<Utterance>): Utterance {
        if (line.stream != Stream.ME || line.droppedReason != null) return line
        if (decoded.none { EchoFilter.confirmsCopy(line.text, line.startMs, line.endMs, it) }) return line
        val start = line.startMs * SAMPLES_PER_MS
        val count = (line.endMs - line.startMs) * SAMPLES_PER_MS
        if (start < 0 || count !in 1..Int.MAX_VALUE.toLong()) return line
        return if (matchesTapes(sources, start, count.toInt())) line.copy(droppedReason = PLAYBACK_ECHO) else line
    }

    /** Compare bounded VAD or sentence windows on the speech worker. A short read proves nothing. */
    private fun matchesTapes(sources: Map<Stream, AudioSource>, start: Long, count: Int): Boolean {
        val mic = sources[Stream.ME] ?: return false
        val reference = sources[Stream.THEM] ?: return false
        if (count < 1_600 || reference.sampleCount - start < count) return false
        return try {
            val local = mic.read(start, count)
            val playback = reference.read(start, count)
            local.size == count && gate.isEcho(local, playback, correlate = true)
        } catch (_: IOException) {
            false // Failed optional evidence cannot erase a recognized line.
        }
    }

    private companion object {
        const val SAMPLES_PER_MS = 16L
    }
}
