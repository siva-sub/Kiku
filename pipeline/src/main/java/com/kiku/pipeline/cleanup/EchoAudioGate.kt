package com.kiku.pipeline.cleanup

import kotlin.math.sqrt

/**
 * Acoustic echo gate for the two-stream capture.
 *
 * The text matcher only drops a mic line when the remote line produced similar words. Playback leaking into the
 * microphone often produces different ASR text, so a meeting with no local speaker can still grow an "In-room"
 * transcript. This gate compares the synchronized mic and playback windows: if the playback reference is loud and
 * the microphone is only a fraction of it, the mic window is echo. It is deliberately conservative; a local voice
 * louder than the leakage is kept.
 *
 * The gate never drops audio or changes timestamps. It only marks the derived mic utterance as dropped, leaving the
 * samples and the speaker spans intact for review.
 */
class EchoAudioGate(
    private val playbackFloorRms: Double = 0.004,
    private val maximumLeakRatio: Double = 0.50,
    private val micFloorRms: Double = 0.001,
    private val correlationFloor: Double = 0.55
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

    /**
     * True when the mic window is dominated by the playback reference and has no convincing local voice.
     * [correlate] also compares the waveform shape, which catches a loud echo that level alone would keep.
     */
    fun isEcho(mic: FloatArray, playback: FloatArray, correlate: Boolean = false): Boolean {
        val evidence = evidence(mic, playback) ?: return false
        if (evidence.ratio <= maximumLeakRatio) return true
        return correlate && correlation(mic, playback) >= correlationFloor
    }

    /**
     * Envelope correlation over short echo delays. Raw waveforms decorrelate across the phone's speaker/mic path,
     * but the 10 ms energy envelope keeps the echo's timing signature even when it is louder than the reference.
     */
    private fun correlation(mic: FloatArray, playback: FloatArray): Double {
        val n = minOf(mic.size, playback.size)
        if (n < 1_600) return 0.0
        val hop = 160
        val micEnvelope = envelope(mic, hop)
        val playbackEnvelope = envelope(playback, hop)
        if (micEnvelope.size < 10 || playbackEnvelope.size < 10) return 0.0
        val maxLag = minOf(playbackEnvelope.size - 1, 50)
        var best = 0.0
        for (lag in 0..maxLag) {
            val size = minOf(micEnvelope.size - lag, playbackEnvelope.size)
            if (size < 10) continue
            var sumA = 0.0
            var sumB = 0.0
            var sumAA = 0.0
            var sumBB = 0.0
            var sumAB = 0.0
            for (index in 0 until size) {
                val a = micEnvelope[index + lag]
                val b = playbackEnvelope[index]
                sumA += a
                sumB += b
                sumAA += a * a
                sumBB += b * b
                sumAB += a * b
            }
            val covariance = sumAB - sumA * sumB / size
            val varianceA = sumAA - sumA * sumA / size
            val varianceB = sumBB - sumB * sumB / size
            if (varianceA <= 0.0 || varianceB <= 0.0) continue
            val value = covariance / kotlin.math.sqrt(varianceA * varianceB)
            if (value > best) best = value
        }
        return best
    }

    private fun envelope(samples: FloatArray, hop: Int): DoubleArray {
        val count = samples.size / hop
        return DoubleArray(count) { index ->
            var energy = 0.0
            val start = index * hop
            for (offset in 0 until hop) {
                val value = samples[start + offset].toDouble()
                energy += value * value
            }
            kotlin.math.sqrt(energy / hop)
        }
    }
}
