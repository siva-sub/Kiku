package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.VadChunkClassifier
import com.kiku.pipeline.asr.VadSegmentEvent
import com.kiku.pipeline.asr.VadSegmenter

/** Consumed on the one bounded inference worker; live/native and explicit batch providers share VAD spans. */
internal interface SegmentPass {
    suspend fun accept(samples: FloatArray, startSample: Long): List<LiveSegment>
    suspend fun finish(): List<LiveSegment>
}

internal class NativeSegmentPass(private val pass: LivePass) : SegmentPass {
    override suspend fun accept(samples: FloatArray, startSample: Long): List<LiveSegment> =
        pass.accept(samples, startSample)
    override suspend fun finish(): List<LiveSegment> = pass.finish()
}

/** An external provider gets one completed VAD span, never a fictional streaming partial. */
internal class BatchSegmentPass(
    id: String,
    stream: Stream,
    vad: VadChunkClassifier,
    private val slot: AsrSlot,
    private val source: AudioSource,
    silenceTimeoutMs: Int
) : SegmentPass {
    private val segmenter = VadSegmenter(id, stream, vad, silenceTimeoutMs = silenceTimeoutMs)
    override suspend fun accept(samples: FloatArray, startSample: Long): List<LiveSegment> =
        decode(segmenter.accept(samples, startSample))
    override suspend fun finish(): List<LiveSegment> = decode(segmenter.finish())
    private suspend fun decode(events: List<VadSegmentEvent>): List<LiveSegment> {
        val completed = mutableListOf<LiveSegment>()
        for (event in events) if (event is VadSegmentEvent.End) {
            val span = event.span
            val audio = source.read(span.startSample, span.sampleCount)
            require(audio.size == span.sampleCount) { "The captured span is not complete on disk" }
            completed += LiveSegment(span, slot.transcribe(audio, null, AsrOptions.FOR_MEETING))
        }
        return completed
    }
}
