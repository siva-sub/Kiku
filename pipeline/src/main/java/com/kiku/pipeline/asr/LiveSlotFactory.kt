package com.kiku.pipeline.asr

import com.kiku.core.Stream

/**
 * Supplies the live recogniser instance for one captured stream.
 *
 * A two-stream session must return **forked slots backed by one prepared model** so ME and THEM have
 * independent native decoder state without loading the large recogniser twice. The default in
 * [TwoPassTranscription] returns the one slot it was given, which is correct only for a single stream.
 */
fun interface LiveSlotFactory {
    fun forStream(stream: Stream): StreamingAsrSlot
}
