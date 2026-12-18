package com.kiku.pipeline.transcript

/**
 * One word as a final recogniser timed it, in absolute session milliseconds.
 *
 * The times come from the model, never from a proportion of a segment: a fabricated timing is worse than a
 * missing one, because the transcript, the meeting file and the player all seek by it (ADR-0004).
 */
data class TimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long
) {
    init {
        require(startMs >= 0) { "a word cannot start before the session: $startMs" }
        require(endMs >= startMs) { "a word cannot end before it starts: $startMs..$endMs" }
    }
}
