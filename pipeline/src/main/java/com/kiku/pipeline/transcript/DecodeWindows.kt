package com.kiku.pipeline.transcript

/** One contiguous stretch of a stream to decode in one model call, addressed in samples and in session time. */
data class DecodeWindow(val startSample: Long, val sampleCount: Int, val startMs: Long) {
    val endSample: Long get() = startSample + sampleCount
}

/**
 * Builds bounded decode windows for a backend that returns word times (ADR-0031).
 *
 * A whole meeting is too large for one PCM array, while decoding one VAD span at a time loses context across
 * pauses. VAD grouping prefers silence for cuts but must also cut continuous speech at the configured limit.
 * Backends that need the original timeline can instead use windows that tile the whole capture.
 */
object DecodeWindows {

    data class Rules(
        /** A window never exceeds this length; 30 s is the segmentation most offline recognisers were trained on. */
        val maxWindowMs: Long = 30_000,
        /** Merge across pauses no longer than this; a longer silence is a natural break. */
        val mergeGapMs: Long = 600
    )

    /** A span as the caller sees it: samples only, so this stays independent of the ASR module. */
    data class Span(val startSample: Long, val endSample: Long)

    /**
     * Covers every nonnegative VAD sample once, in order, ignoring empty or reversed spans.
     * A pause is bridged only if the entire uncovered suffix of the next span also fits.
     * Rejects unsupported window sizes or plans too large to materialize on-device.
     */
    fun group(spans: List<Span>, rules: Rules = Rules()): List<DecodeWindow> {
        val maxSamples = maxSamples(rules)
        require(rules.mergeGapMs >= 0) { "mergeGapMs must be nonnegative" }
        // No gap longer than the maximum window could be bridged, so bound it before multiplying.
        val mergeGapSamples = minOf(rules.mergeGapMs, rules.maxWindowMs) * SAMPLES_PER_MS
        return buildList {
            var start = 0L
            var end = 0L
            for (span in spans.sortedBy { it.startSample }) {
                // The pending end is also the furthest sample already covered by any earlier window.
                val nextStart = maxOf(end, span.startSample)
                if (span.endSample <= nextStart) continue
                if (start < end && nextStart - end <= mergeGapSamples && span.endSample - start <= maxSamples) {
                    end = span.endSample
                } else {
                    if (start < end) add(window(start, end))
                    start = nextStart
                    end = span.endSample
                    val chunks = checkedWindowCount(end - start, maxSamples, size)
                    // Leave the last chunk pending so it can still merge with a later span.
                    repeat(chunks - 1) {
                        val cut = start + maxSamples
                        add(window(start, cut))
                        start = cut
                    }
                }
            }
            if (start < end) add(window(start, end))
        }
    }

    /** Tiles [0, sampleCount) without gaps, overlap or padding. Rejects unsupported capture or window sizes. */
    fun wholeCapture(sampleCount: Long, rules: Rules = Rules()): List<DecodeWindow> {
        require(sampleCount >= 0) { "sampleCount must be nonnegative" }
        val maxSamples = maxSamples(rules)
        return List(checkedWindowCount(sampleCount, maxSamples)) { index ->
            val start = index * maxSamples
            val length = minOf(maxSamples, sampleCount - start)
            window(start, start + length)
        }
    }

    private fun maxSamples(rules: Rules): Long {
        require(rules.maxWindowMs in 1..Int.MAX_VALUE / SAMPLES_PER_MS) {
            "maxWindowMs must produce a positive window sample count that fits in an Int"
        }
        return rules.maxWindowMs * SAMPLES_PER_MS
    }

    private fun checkedWindowCount(sampleCount: Long, maxSamples: Long, alreadyAdded: Int = 0): Int {
        val count = if (sampleCount == 0L) 0L else 1 + (sampleCount - 1) / maxSamples
        require(count <= MAX_WINDOW_COUNT - alreadyAdded) { "Decode plan exceeds $MAX_WINDOW_COUNT windows" }
        return count.toInt()
    }

    private fun window(startSample: Long, endSample: Long): DecodeWindow =
        DecodeWindow(startSample, (endSample - startSample).toInt(), startSample / SAMPLES_PER_MS)

    private const val SAMPLES_PER_MS = 16L // 16 kHz capture clock
    private const val MAX_WINDOW_COUNT = 1_000_000 // Bound the eagerly materialized plan even for tiny windows.
}
