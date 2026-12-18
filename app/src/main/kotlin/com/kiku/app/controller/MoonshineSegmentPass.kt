package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.pipeline.asr.DiarizedLiveSegment
import com.kiku.pipeline.asr.DiarizingLiveEngine
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpeechSpan

/**
 * Feeds one captured stream to a diarizing live engine and converts its completed lines into Kiku spans.
 *
 * Moonshine's line times are relative to the start of the stream; the capture cursor supplies the absolute sample
 * offset, so the durable span is sample-identical to the audio on disk.
 */
internal class MoonshineSegmentPass(
    private val sessionId: String,
    private val stream: Stream,
    private val engine: DiarizingLiveEngine,
    private val onPartial: (Stream, String, String) -> Unit = { _, _, _ -> }
) : SegmentPass, AutoCloseable {

    private var streamStartSample: Long? = null
    private var fedSamples = 0L
    private var sequence = 0
    private var openId: String? = null
    private var lastCluster: Long? = null

    fun start() = engine.start()

    override suspend fun accept(samples: FloatArray, startSample: Long): List<LiveSegment> {
        if (streamStartSample == null) streamStartSample = startSample
        fedSamples += samples.size
        val completed = engine.accept(samples)
        val partial = engine.partialText()
        if (partial.isNotBlank()) {
            val id = openId ?: nextId().also { openId = it }
            onPartial(stream, id, partial)
        }
        return completed.map(::toLiveSegment)
    }

    override suspend fun finish(): List<LiveSegment> = engine.finish().map(::toLiveSegment)

    override fun close() = engine.close()

    private fun toLiveSegment(line: DiarizedLiveSegment): LiveSegment {
        val base = streamStartSample ?: 0L
        val start = base + line.startSample
        val end = start + line.sampleCount
        val span = SpeechSpan(
            id = openId ?: nextId(),
            stream = stream,
            startSample = start,
            endSample = end,
            voicedSamples = line.sampleCount
        )
        openId = null
        val cluster = line.cluster ?: lastCluster
        if (line.cluster != null) lastCluster = line.cluster
        return LiveSegment(span, line.text, cluster)
    }

    private fun nextId(): String = "$sessionId/${stream.name.lowercase()}/moonshine-${++sequence}"
}
