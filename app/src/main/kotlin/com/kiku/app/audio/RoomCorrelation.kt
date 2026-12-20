package com.kiku.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Scratch for the saved-audio worker. One zero-padded FFT correlation covers every candidate delay
 * without scanning 200 ms of history for every sample. Buffers are reused and never shared across jobs.
 */
internal class RoomCorrelation {
    private val mic = DoubleArray(SIZE)
    private val micImaginary = DoubleArray(SIZE)
    private val reference = DoubleArray(SIZE)
    private val referenceImaginary = DoubleArray(SIZE)

    /** Returns dot(microphone, playback delayed by d) at index d, valid for 0..history until reuse. */
    fun compute(microphone: FloatArray, playback: FloatArray, history: Int): DoubleArray {
        require(microphone.size + history == playback.size && playback.size <= SIZE)
        mic.fill(0.0)
        micImaginary.fill(0.0)
        reference.fill(0.0)
        referenceImaginary.fill(0.0)
        for (i in microphone.indices) mic[i + history] = microphone[i].toDouble()
        for (i in playback.indices) reference[i] = playback[i].toDouble()
        transform(mic, micImaginary, inverse = false)
        transform(reference, referenceImaginary, inverse = false)
        for (i in mic.indices) {
            val real = mic[i] * reference[i] + micImaginary[i] * referenceImaginary[i]
            micImaginary[i] = micImaginary[i] * reference[i] - mic[i] * referenceImaginary[i]
            mic[i] = real
        }
        transform(mic, micImaginary, inverse = true)
        for (i in 0..history) mic[i] /= SIZE.toDouble()
        return mic
    }

    private fun transform(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean) {
        for (i in real.indices) {
            val j = reversed[i]
            if (j > i) {
                val r = real[i]
                val im = imaginary[i]
                real[i] = real[j]
                imaginary[i] = imaginary[j]
                real[j] = r
                imaginary[j] = im
            }
        }
        val sines = if (inverse) inverseSines else forwardSines
        var half = 1
        while (half < SIZE) {
            val stride = SIZE / (2 * half)
            for (base in 0 until SIZE step half * 2) {
                for (i in base until base + half) {
                    val j = i + half
                    val k = (i - base) * stride
                    val re = real[j] * cosines[k] - imaginary[j] * sines[k]
                    val im = real[j] * sines[k] + imaginary[j] * cosines[k]
                    real[j] = real[i] - re
                    imaginary[j] = imaginary[i] - im
                    real[i] += re
                    imaginary[i] += im
                }
            }
            half *= 2
        }
    }

    private companion object {
        const val BITS = 14
        const val SIZE = 1 shl BITS
        val reversed = IntArray(SIZE) { Integer.reverse(it) ushr (32 - BITS) }
        val cosines = DoubleArray(SIZE / 2) { cos(2 * PI * it / SIZE) }
        val inverseSines = DoubleArray(SIZE / 2) { sin(2 * PI * it / SIZE) }
        val forwardSines = DoubleArray(SIZE / 2) { -inverseSines[it] }
    }
}
