package com.kiku.ml.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Centered zero-padded 4 kHz low-pass for [SepFormer], on its bounded inference worker. */
internal object HalfBandResampler {
    // Blackman-windowed sinc. The center tap is 1/2 and all other even taps vanish at half-band.
    // Store just the positive odd taps and normalize both phases for unity DC gain.
    private const val RADIUS = 32
    private val taps = FloatArray(RADIUS / 2) { i ->
        val k = 2 * i + 1
        val phase = PI * k / RADIUS
        val window = 0.42 + 0.5 * cos(phase) + 0.08 * cos(2 * phase)
        (window * sin(PI * k / 2) / (PI * k)).toFloat()
    }.also { weights ->
        val gain = 0.25f / weights.sum()
        for (i in weights.indices) weights[i] *= gain
    }

    /** Filter before decimation, retaining the even sample at the end of an odd-length buffer. */
    fun downsample(samples: FloatArray): FloatArray = FloatArray((samples.size + 1) / 2) { i ->
        val center = 2 * i
        var value = 0.5f * samples[center]
        for (j in taps.indices) {
            val distance = 2 * j + 1
            value += taps[j] * (samples.at(center - distance) + samples.at(center + distance))
        }
        value
    }

    /** Interpolate the missing odd samples on the original time grid, without group delay. */
    fun upsample(samples: FloatArray, length: Int): FloatArray = FloatArray(length) { i ->
        val center = i / 2
        if (i % 2 == 0) {
            samples[center]
        } else {
            var value = 0f
            for (j in taps.indices) value += taps[j] * (samples.at(center - j) + samples.at(center + j + 1))
            value * 2
        }
    }

    private fun FloatArray.at(index: Int): Float = if (index in indices) this[index] else 0f
}
