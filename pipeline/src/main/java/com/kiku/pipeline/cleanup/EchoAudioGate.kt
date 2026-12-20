package com.kiku.pipeline.cleanup

import kotlin.math.abs
import kotlin.math.sqrt

/** Compare the same samples on the two capture tapes. Gain alone is never evidence of echo. */
class EchoAudioGate(
    private val playbackFloorRms: Double = 0.004,
    private val maximumLeakRatio: Double = 0.50,
    private val micFloorRms: Double = 0.001,
    private val correlationFloor: Double = 0.91
) {
    data class Evidence(
        val micRms: Double,
        val playbackRms: Double,
        val ratio: Double
    )

    fun evidence(mic: FloatArray, playback: FloatArray): Evidence? {
        if (mic.isEmpty() || playback.isEmpty()) return null
        val n = minOf(mic.size, playback.size)
        if (n < 160) return null
        var micEnergy = 0.0
        var playbackEnergy = 0.0
        for (index in 0 until n) {
            val m = mic[index].toDouble()
            val p = playback[index].toDouble()
            micEnergy += m * m
            playbackEnergy += p * p
        }
        val micRms = sqrt(micEnergy / n)
        val playbackRms = sqrt(playbackEnergy / n)
        if (playbackRms < playbackFloorRms || micRms < micFloorRms) return null
        return Evidence(micRms, playbackRms, micRms / playbackRms)
    }

    /** A playback-only echo must explain the whole microphone turn, including any quiet interruption. */
    fun isEcho(mic: FloatArray, playback: FloatArray, correlate: Boolean = false): Boolean {
        if (mic.size < MIN_SAMPLES || playback.size < mic.size) return false
        val levels = evidence(mic, playback) ?: return false
        if (!correlate && levels.ratio > maximumLeakRatio) return false
        val reference = envelope(playback, mic.size / HOP)
        val limit = minOf(MAX_LAG * HOP, mic.size / 4)
        // A 5 ms offset can split every onset between bins. Retry that phase only on an envelope
        // miss, never after a local voice or the full waveform has contradicted a match.
        for (phase in 0 until HOP step HOP / 2) {
            val local = envelope(mic, (mic.size - phase) / HOP, phase)
            val delay = matchingDelay(local, reference, (limit - phase) / HOP) ?: continue
            if (hasLocalSpeech(local, reference, delay, levels)) return false
            val lag = sampleDelay(mic, playback, delay * HOP + phase)
            return waveformMatches(mic, playback, lag, levels, steady = false)
        }
        return waveformMatches(mic, playback, 0, levels, steady = true)
    }

    /** 10 ms RMS windows tolerate phase changes at the speaker. Never match a tiny fragment of the turn. */
    private fun matchingDelay(local: DoubleArray, reference: DoubleArray, limit: Int): Int? {
        var best = correlationFloor
        var delay: Int? = null
        for (lag in 0..limit) {
            val score = correlation(local, reference, lag)
            if (score >= best) {
                best = score
                delay = lag
            }
        }
        return delay
    }

    private fun correlation(local: DoubleArray, reference: DoubleArray, lag: Int): Double {
        val size = local.size - lag
        var sumA = 0.0
        var sumB = 0.0
        var sumAA = 0.0
        var sumBB = 0.0
        var sumAB = 0.0
        for (index in 0 until size) {
            val a = local[index + lag]
            val b = reference[index]
            sumA += a
            sumB += b
            sumAA += a * a
            sumBB += b * b
            sumAB += a * b
        }
        val varianceA = sumAA - sumA * sumA / size
        val varianceB = sumBB - sumB * sumB / size
        if (varianceA < 0.01 * sumAA || varianceB < 0.01 * sumBB) return 0.0
        return (sumAB - sumA * sumB / size) / sqrt(varianceA * varianceB)
    }

    private fun hasLocalSpeech(local: DoubleArray, remote: DoubleArray, lag: Int, levels: Evidence): Boolean {
        val floor = maxOf(micFloorRms, levels.micRms * 0.12)
        var unexplained = 0
        for (i in local.indices) {
            val predicted = if (i < lag) 0.0 else remote[i - lag] * levels.ratio
            unexplained = if (local[i] > predicted * 1.6 + floor) unexplained + 1 else 0
            if (unexplained >= 6) return true
        }
        return false
    }

    /** Refine one envelope hop on the speech worker, sampling at most 2,048 points per candidate. */
    private fun sampleDelay(mic: FloatArray, playback: FloatArray, coarse: Int): Int {
        val stride = (mic.size + 2_047) / 2_048
        var best = 0.0
        var lag = coarse
        for (offset in maxOf(0, coarse - HOP)..(coarse + HOP)) {
            var product = 0.0
            for (i in 0 until mic.size - offset step stride) product += mic[i + offset].toDouble() * playback[i]
            if (abs(product) > best) {
                best = abs(product)
                lag = offset
            }
        }
        return lag
    }

    /** A short second voice can disappear in the score for an entire twelve-second VAD span. */
    private fun waveformMatches(
        mic: FloatArray, playback: FloatArray, lag: Int, levels: Evidence, steady: Boolean
    ): Boolean {
        val overall = similarity(mic, playback, lag, mic.size, lag, 0.0)
        // Without envelope evidence only accept an almost exact scaled waveform.
        val required = if (steady) 0.94 else sqrt(0.5)
        if (!overall.isFinite() || overall < required) return false
        val floor = maxOf(micFloorRms, levels.micRms * 0.20)
        // Squared cosine is the energy explained by a scaled copy. A sustained second voice can
        // raise the whole-turn residual: never let that mask more than 1/8 of an active block.
        val allowed = (4 * (1 - overall * overall)).coerceIn(0.01, 0.125)
        for (offset in lag until mic.size step MIN_SAMPLES) {
            val end = minOf(offset + MIN_SAMPLES, mic.size)
            // Anchor a full block at the last sample rather than ignoring a short tail.
            val start = maxOf(lag, end - MIN_SAMPLES)
            // Half-millisecond bins tolerate speaker coloration on consonants. The whole-turn test
            // above still uses the full waveform so two unrelated recordings cannot match by rhythm.
            val block = similarity(mic, playback, start, end, lag, floor, width = 8)
            if (1 - block * block > allowed) return false
            if (hasExtraSignal(mic, playback, start, end, lag, levels, allowed)) return false
        }
        return true
    }

    /**
     * Eight-sample sums cancel energy around 2 kHz. Check the unfiltered block for additional speech
     * on the same bounded worker. Fit the reference and its previous sample to allow speaker coloration;
     * a quieter copy or stationary background alone must not veto an echo. No PCM is retained.
     */
    private fun hasExtraSignal(
        mic: FloatArray, playback: FloatArray, start: Int, end: Int, lag: Int, levels: Evidence, allowed: Double
    ): Boolean {
        var local = 0.0
        var reference = 0.0
        var prior = 0.0
        var product = 0.0
        var priorProduct = 0.0
        var adjacent = 0.0
        for (i in start until end) {
            val m = mic[i].toDouble()
            val p = playback[i - lag].toDouble()
            val q = if (i == lag) 0.0 else playback[i - lag - 1].toDouble()
            local += m * m
            reference += p * p
            prior += q * q
            product += m * p
            priorProduct += m * q
            adjacent += p * q
        }
        val noise = maxOf(micFloorRms * micFloorRms, levels.micRms * levels.micRms * allowed) * (end - start)
        if (local <= reference * levels.ratio * levels.ratio + noise) return false
        if (reference == 0.0) return true
        // Remove the best scaled copy, then project onto the part of the prior sample it cannot explain.
        val residual = local - product * product / reference
        val variance = prior - adjacent * adjacent / reference
        val cross = priorProduct - product * adjacent / reference
        val remaining = if (variance > 0.0) residual - cross * cross / variance else residual
        return remaining > maxOf(noise, local * allowed)
    }

    private fun similarity(
        mic: FloatArray, playback: FloatArray, start: Int, end: Int, lag: Int, floor: Double, width: Int = 1
    ): Double {
        var local = 0.0
        var reference = 0.0
        var product = 0.0
        for (i in start..end - width step width) {
            var m = 0.0
            var p = 0.0
            for (j in i until i + width) {
                m += mic[j]
                p += playback[j - lag]
            }
            local += m * m
            reference += p * p
            product += m * p
        }
        if (local < floor * floor * width * (end - start)) return 1.0
        if (local == 0.0 || reference == 0.0) return 0.0
        return abs(product) / sqrt(local * reference)
    }

    private fun envelope(samples: FloatArray, frames: Int, phase: Int = 0) = DoubleArray(frames) { index ->
        var energy = 0.0
        val start = index * HOP + phase
        for (offset in 0 until HOP) {
            val value = samples[start + offset].toDouble()
            energy += value * value
        }
        sqrt(energy / HOP)
    }

    private companion object {
        const val HOP = 160
        const val MIN_SAMPLES = 1_600
        const val MAX_LAG = 50
    }
}
