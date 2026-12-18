package com.kiku.pipeline.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** Stateful windowed-sinc resampling; chunk boundaries cannot change the waveform or sample clock. */
class PcmResampler(private val inputRate: Int, private val outputRate: Int = 16_000) {
    private var buffer = ShortArray(0)
    private var offset = 0L
    private var received = 0L
    private var produced = 0L
    private var finished = false
    private val ratio = inputRate.toDouble() / outputRate
    private val kernels: Array<DoubleArray>

    init {
        require(inputRate in 8_000..192_000 && outputRate in 8_000..192_000) { "unsupported sample rate" }
        val cutoff = 0.47 * min(1.0, outputRate.toDouble() / inputRate)
        kernels = Array(PHASES) { phase ->
            val fraction = phase.toDouble() / PHASES
            val taps = DoubleArray(RADIUS * 2) { index ->
                val x = index - RADIUS + 1 - fraction
                val sinc = if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
                sinc * (0.5 + 0.5 * cos(PI * x / RADIUS))
            }
            val sum = taps.sum()
            DoubleArray(taps.size) { taps[it] / sum }
        }
    }

    fun accept(samples: ShortArray): ShortArray {
        check(!finished) { "resampler is finished" }
        if (inputRate == outputRate) { received += samples.size; produced += samples.size; return samples.copyOf() }
        buffer += samples
        received += samples.size
        return drain(tail = false)
    }

    /** Pad only the filter's edge, never the recording duration, and emit exactly the remaining timebase. */
    fun finish(): ShortArray {
        if (finished) return ShortArray(0)
        finished = true
        return if (inputRate == outputRate) ShortArray(0) else drain(tail = true)
    }

    private fun drain(tail: Boolean): ShortArray {
        if (buffer.isEmpty()) return ShortArray(0)
        val outputs = ArrayList<Short>()
        while (true) {
            val position = produced * ratio
            if (position >= received || !tail && position + RADIUS >= received) break
            val center = floor(position).toLong()
            val phase = ((position - center) * PHASES).toInt().coerceIn(0, PHASES - 1)
            val kernel = kernels[phase]
            var sample = 0.0
            for (tap in kernel.indices) {
                val absolute = (center + tap - RADIUS + 1).coerceIn(0, received - 1)
                val local = (absolute - offset).toInt().coerceIn(buffer.indices)
                sample += buffer[local] * kernel[tap]
            }
            outputs += sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            produced++
        }
        val discardUntil = (floor(produced * ratio).toLong() - RADIUS).coerceAtLeast(offset)
        val discard = (discardUntil - offset).toInt().coerceAtMost(buffer.size)
        if (discard > 0) { buffer = buffer.copyOfRange(discard, buffer.size); offset += discard }
        return outputs.toShortArray()
    }

    private companion object {
        const val RADIUS = 16
        const val PHASES = 1024
    }
}
