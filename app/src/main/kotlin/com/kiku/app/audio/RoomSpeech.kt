package com.kiku.app.audio

import com.kiku.pipeline.asr.AudioSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 16 kHz microphone copy with time-aligned loudspeaker leakage removed. One live or saved-audio
 * worker owns each instance. Absolute hop boundaries make seeks independent of read partitioning; only
 * the last frame, one blended hop and fixed-size analysis scratch survive a read.
 */
internal class RoomSpeech(
    private val microphone: AudioSource,
    private val playback: AudioSource,
    private val checkActive: () -> Unit = {}
) : AudioSource {
    override val sampleCount: Long get() = microphone.sampleCount
    private val correlation = RoomCorrelation()
    private val covariance = Array(TAPS) { DoubleArray(it + 1) }
    private val micBand = FloatArray(2 * HOP)
    private val playbackBand = FloatArray(2 * HOP + HISTORY)
    private val echo = FloatArray(2 * HOP)
    private var frameStart = -1L
    private var frame = FloatArray(0)
    private var hopStart = -1L
    private var hopEnd = -1L
    private var hop = FloatArray(0)

    /** Live work tape and saved recovery use the same saturation and rounding. */
    fun readPcm(startSample: Long, count: Int): ShortArray {
        val samples = read(startSample, count)
        return ShortArray(samples.size) { (samples[it] * 32768f).roundToInt().coerceIn(-32768, 32767).toShort() }
    }

    override fun read(startSample: Long, count: Int): FloatArray {
        val start = startSample.coerceAtLeast(0)
        val end = sampleCount
        if (count <= 0 || start >= end) return FloatArray(0)
        val output = FloatArray(minOf(count.toLong(), end - start).toInt())
        var written = 0
        while (written < output.size) {
            checkActive()
            val position = start + written
            val offset = (position % HOP).toInt()
            val boundary = position - offset
            if (hopStart != boundary || hopEnd != end) {
                hop = renderHop(boundary, end)
                hopStart = boundary
                hopEnd = end
            }
            val take = minOf(output.size - written, hop.size - offset)
            hop.copyInto(output, written, offset, offset + take)
            written += take
        }
        return output
    }

    private fun renderHop(start: Long, end: Long): FloatArray {
        if (start == 0L) return processed(0, end).copyOf(minOf(end, HOP.toLong()).toInt())
        val left = processed(start - HOP, end)
        // Do not fit an increasingly short last frame. The previous frame already contains the entire tail.
        if (end - start <= HOP) return left.copyOfRange(HOP, left.size)
        val right = processed(start, end)
        return FloatArray(HOP) { i ->
            val x = left[i + HOP]
            x + (right[i] - x) * fade[i]
        }
    }

    private fun processed(start: Long, end: Long): FloatArray {
        val size = minOf(end - start, 2L * HOP).toInt()
        if (frameStart == start && frame.size == size) return frame
        checkActive()
        val mic = microphone.read(start, size)
        check(mic.size == size)
        frame = recover(start, mic)
        frameStart = start
        return frame
    }

    private fun recover(start: Long, mic: FloatArray): FloatArray {
        val from = (start - HISTORY).coerceAtLeast(0)
        val available = playback.sampleCount - from
        val power = energy(mic)
        if (available <= 0 || mic.size < MIN_FIT || power < mic.size * NOISE_FLOOR) return mic
        val offset = HISTORY - (start - from).toInt()
        val size = mic.size + HISTORY
        val count = minOf(available, (size - offset).toLong()).toInt()
        val samples = playback.read(from, count)
        check(samples.size == count)
        val reference = if (count == size) samples else samples.copyInto(FloatArray(size), offset)
        val referencePower = energy(reference)
        if (referencePower < mic.size * NOISE_FLOOR) return mic
        // Pre-emphasize only for estimation. A near-constant track carries no usable timing information.
        val highMic = emphasize(mic, micBand)
        val highReference = emphasize(reference, playbackBand)
        val highPower = energy(highMic)
        if (highPower < power * 0.05 || energy(highReference) < referencePower * 0.05) return mic
        val cross = correlation.compute(highMic, highReference, HISTORY)
        val peak = delay(highReference, cross, highPower) ?: return mic
        val first = (peak - 60).coerceIn(0, HISTORY - TAPS + 1)
        checkActive()
        val filter = fit(highReference, cross, first) ?: return mic
        checkActive()
        return subtract(mic, reference, power, first, filter)
    }

    /** A running reference energy keeps the normalized peak comparable at both ends of the search. */
    private fun delay(reference: FloatArray, cross: DoubleArray, power: Double): Int? {
        var best = 0.075
        var peak: Int? = null
        var sum = energy(reference, HISTORY)
        for (lag in 0..HISTORY) {
            if (sum > NOISE_FLOOR * (reference.size - HISTORY)) {
                val score = abs(cross[lag]) / sqrt(sum * power)
                if (score > best) {
                    best = score
                    peak = lag
                }
            }
            if (lag < HISTORY) {
                val entering = reference[HISTORY - lag - 1].toDouble()
                val leaving = reference[reference.lastIndex - lag].toDouble()
                sum += entering * entering - leaving * leaving
            }
        }
        return peak
    }

    /**
     * Compute the exact finite-window autocorrelation matrix for the 256-tap Wiener filter. Along each
     * diagonal only the entering and leaving products change. Keeping those edge terms avoids treating
     * a loud vowel just outside the window as noise throughout a quiet frame.
     */
    private fun fit(reference: FloatArray, cross: DoubleArray, first: Int): DoubleArray? {
        val begin = HISTORY - first
        val end = reference.size - first
        // Seed four diagonals together to reuse each reference sample in the longest loop.
        for (lag in 0 until TAPS step 4) {
            var a = 0.0
            var b = 0.0
            var c = 0.0
            var d = 0.0
            for (i in begin until end) {
                val v = reference[i].toDouble()
                val k = i - lag
                a += v * reference[k]
                b += v * reference[k - 1]
                c += v * reference[k - 2]
                d += v * reference[k - 3]
            }
            covariance[lag][0] = a
            covariance[lag + 1][0] = b
            covariance[lag + 2][0] = c
            covariance[lag + 3][0] = d
        }
        for (lag in 0 until TAPS) {
            var sum = covariance[lag][0]
            for (j in 1 until TAPS - lag) {
                sum += reference[begin - j].toDouble() * reference[begin - j - lag]
                sum -= reference[end - j].toDouble() * reference[end - j - lag]
                covariance[lag + j][j] = sum
            }
        }
        return solve(cross, first)
    }

    /** In-place Cholesky solve with diagonal loading to stabilize highly correlated speech samples. */
    private fun solve(cross: DoubleArray, first: Int): DoubleArray? {
        val ridge = 0.018 * covariance[0][0]
        val taps = DoubleArray(TAPS) { cross[first + it] }
        for (i in taps.indices) {
            val row = covariance[i]
            for (j in 0 until i) {
                val previous = covariance[j]
                var value = row[j]
                for (k in 0 until j) value -= row[k] * previous[k]
                row[j] = value / previous[j]
                taps[i] -= row[j] * taps[j]
            }
            var diagonal = row[i] + ridge
            for (j in 0 until i) diagonal -= row[j] * row[j]
            if (diagonal <= 0.0 || !diagonal.isFinite()) return null
            row[i] = sqrt(diagonal)
            taps[i] /= row[i]
        }
        for (i in taps.indices.reversed()) {
            val row = covariance[i]
            taps[i] /= row[i]
            for (j in 0 until i) taps[j] -= row[j] * taps[i]
        }
        return taps
    }

    /** Four independent sums share each tap without reordering any individual sample’s additions. */
    private fun predict(mic: FloatArray, reference: FloatArray, first: Int, taps: DoubleArray): Double {
        var projected = 0.0
        val aligned = mic.size - mic.size % 4
        for (i in 0 until aligned step 4) {
            val start = HISTORY + i - first
            var a = 0.0
            var b = 0.0
            var c = 0.0
            var d = 0.0
            for (j in taps.indices) {
                val tap = taps[j]
                val k = start - j
                a += tap * reference[k]
                b += tap * reference[k + 1]
                c += tap * reference[k + 2]
                d += tap * reference[k + 3]
            }
            echo[i] = a.toFloat()
            echo[i + 1] = b.toFloat()
            echo[i + 2] = c.toFloat()
            echo[i + 3] = d.toFloat()
            projected += a * mic[i]
            projected += b * mic[i + 1]
            projected += c * mic[i + 2]
            projected += d * mic[i + 3]
        }
        for (i in aligned until mic.size) {
            val start = HISTORY + i - first
            var sample = 0.0
            for (j in taps.indices) sample += taps[j] * reference[start - j]
            echo[i] = sample.toFloat()
            projected += sample * mic[i]
        }
        return projected
    }

    private fun subtract(
        mic: FloatArray, reference: FloatArray, power: Double, first: Int, taps: DoubleArray
    ): FloatArray {
        val projected = predict(mic, reference, first, taps)
        val predicted = energy(echo, to = mic.size)
        // A high correlation peak alone can come from unrelated vowels. Demand substantial explained
        // power and only compensate a small amount of shrinkage from regularization.
        if (predicted <= 0.0 || projected < 0.2 * power || !projected.isFinite()) return mic
        val compensation = (projected / predicted).coerceIn(0.0, 1.08)
        var peak = 0.0
        val residual = FloatArray(mic.size) { i ->
            val sample = mic[i] - compensation * echo[i]
            peak = maxOf(peak, abs(sample))
            sample.toFloat()
        }
        val remaining = energy(residual)
        if (!remaining.isFinite() || remaining >= power) return mic
        val rms = sqrt(remaining / mic.size)
        // Do not scale up the tiny residue left by a nearly perfect playback match.
        val gain = if (rms < 0.00035 || remaining < power * 0.0015) 1.0
            else minOf(4.0, 0.015 / rms, 0.95 / peak).coerceAtLeast(1.0)
        // A headset switch can end leakage inside an otherwise good 800 ms fit. Reject a local
        // 3 dB power increase before applying gain, rather than injecting inverted phone speech.
        for (start in mic.indices step LOCAL_CHECK) {
            val end = minOf(start + LOCAL_CHECK, mic.size)
            val unsupported = energy(residual, start, end) >= 2.0 * energy(mic, start, end)
            for (i in start until end) {
                residual[i] = if (unsupported || abs(mic[i]) <= 2f / 32768 || echo[i] == 0f) mic[i]
                    else (residual[i] * gain).coerceIn(-1.0, 1.0).toFloat()
            }
        }
        return residual
    }

    private fun emphasize(x: FloatArray, scratch: FloatArray): FloatArray {
        val band = if (scratch.size == x.size) scratch else FloatArray(x.size)
        for (i in 1 until x.size) band[i] = x[i] - 0.8f * x[i - 1]
        return band
    }

    private fun energy(samples: FloatArray, from: Int = 0, to: Int = samples.size): Double {
        var sum = 0.0
        for (i in from until to) sum += samples[i].toDouble() * samples[i]
        return sum
    }

    companion object {
        const val HOP = 6_400
        private const val HISTORY = 3_200
        private const val LOCAL_CHECK = 160 // 10 ms
        private const val TAPS = 256
        private const val MIN_FIT = 2_048
        private const val NOISE_FLOOR = 1e-8
        private val fade = FloatArray(HOP) { (0.5 - 0.5 * cos(PI * it / HOP)).toFloat() }
    }
}
