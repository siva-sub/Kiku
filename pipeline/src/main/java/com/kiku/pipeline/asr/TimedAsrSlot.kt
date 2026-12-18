package com.kiku.pipeline.asr

import com.kiku.pipeline.transcript.TimedTranscription

/**
 * A recogniser that can transcribe a whole stream and return model-provided word times.
 *
 * The final pass wants one decode over the stream, not one per VAD span (ADR-0031). Not every backend can do
 * it: the platform recogniser cannot, and a batch provider returns text without times. [AsrSlot.capabilities]
 * stays the contract for what the UI may promise; this interface only says the backend *can* be asked, and a
 * failed or empty [transcribeTimed] must fall back to [AsrSlot.transcribe], never to fabricated times.
 */
interface TimedAsrSlot : AsrSlot {

    /** Decode the whole stream once and return its text with word times. */
    suspend fun transcribeTimed(
        samples: FloatArray,
        options: AsrOptions = AsrOptions.FOR_MEETING
    ): TimedTranscription
}
