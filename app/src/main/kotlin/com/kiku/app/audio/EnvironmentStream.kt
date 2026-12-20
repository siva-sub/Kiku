package com.kiku.app.audio

import kotlin.math.roundToInt

/**
 * DPDFNet2 at 16 kHz looks four hops ahead (640 samples, verified by cross-correlation in the
 * public speech check, docs/reversible-cleanup.md). Trim that delay before blending with the original;
 * otherwise consonants double and the two channels drift. One instance per mic worker, no shared state.
 */
internal class EnvironmentStream {
    private var remainingDelay = LOOKAHEAD
    private var original = ShortArray(0)
    val complete: Boolean get() = original.isEmpty()

    fun enqueue(samples: ShortArray) {
        check(original.size + samples.size <= 2 * BLOCK) { "Noise reduction stopped returning audio" }
        original += samples
    }

    fun accept(processed: FloatArray): ShortArray {
        val start = minOf(remainingDelay, processed.size)
        remainingDelay -= start
        val count = minOf(processed.size - start, original.size)
        val result = ShortArray(count) { i ->
            val estimate = processed[start + i]
            check(estimate.isFinite()) { "Invalid noise reduction output" }
            val sample = 0.55f * original[i] + 0.45f * estimate.coerceIn(-1f, 1f) * 32768f
            sample.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        original = original.copyOfRange(count, original.size)
        return result
    }

    companion object {
        const val LOOKAHEAD = 640
        const val BLOCK = 4096
    }
}
