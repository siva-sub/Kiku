package com.kiku.pipeline.asr

/**
 * One completed streaming-ASR line that also carries a diarization cluster.
 *
 * Times are sample offsets from the start of the stream, not from the session, so the caller can translate them
 * into the durable capture timeline. [speaker] is null for engines that transcribe without diarization.
 */
data class DiarizedLiveSegment(
    val startSample: Long,
    val sampleCount: Int,
    val text: String,
    /** Diarizer cluster index within its stream; null when the engine produced no speaker span. */
    val cluster: Long?
) {
    init {
        require(startSample >= 0) { "startSample must not be negative" }
        require(sampleCount > 0) { "a diarized line must carry audio" }
    }

    val endSample: Long get() = startSample + sampleCount
}
