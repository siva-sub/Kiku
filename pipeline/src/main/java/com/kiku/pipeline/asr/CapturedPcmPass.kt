package com.kiku.pipeline.asr

import com.kiku.core.Stream

/** Fixed-width, non-overlapping inference windows. These boundaries are neither speech nor speaker turns. */
internal class CapturedPcmPass(
    private val sessionId: String,
    private val stream: Stream,
    private val slot: StreamingAsrSlot,
    private val maxSegmentSamples: Int,
    private val onPartial: (Stream, String, String) -> Unit,
) {
    private var nextSample: Long? = null
    private var windowStart = 0L
    private var buffered = 0
    private var finished = false

    suspend fun accept(samples: FloatArray, startSample: Long?): List<LiveSegment> {
        if (samples.isEmpty()) return emptyList()
        check(!finished) { "Cannot feed a finished captured PCM stream" }
        val start = nextSample ?: startSample ?: 0L
        require(start >= 0 && (startSample == null || startSample == start)) { "Noncontiguous capture sample clock" }
        require(start <= Long.MAX_VALUE - samples.size) { "Capture sample clock overflow" }
        val completed = mutableListOf<LiveSegment>()
        var offset = 0
        while (offset < samples.size) {
            if (buffered == 0) windowStart = start + offset
            val take = minOf(samples.size - offset, maxSegmentSamples - buffered)
            val partial = slot.accept(samples.copyOfRange(offset, offset + take))
            offset += take
            buffered += take
            nextSample = start + offset
            onPartial(stream, windowId(), partial)
            if (buffered == maxSegmentSamples) completed += closeWindow()
        }
        return completed
    }

    suspend fun finish(): List<LiveSegment> {
        if (finished) return emptyList()
        finished = true
        return if (buffered > 0) listOf(closeWindow()) else emptyList()
    }

    private fun windowId() = "$sessionId-${stream.name}-pcm-$windowStart"

    private suspend fun closeWindow(): LiveSegment {
        val span = SpeechSpan(
            id = windowId(),
            stream = stream,
            startSample = windowStart,
            endSample = checkNotNull(nextSample),
            voicedSamples = 0, // The ungated policy makes no assertion about voicing.
            boundaryOrigin = AsrAudioRouting.CAPTURED_PCM,
        )
        val text = slot.finishSegment()
        buffered = 0
        return LiveSegment(span, text)
    }
}
