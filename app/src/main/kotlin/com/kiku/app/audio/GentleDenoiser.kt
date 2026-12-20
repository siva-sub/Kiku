package com.kiku.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A conservative stationary-noise fallback for recordings without a local model. Only the
 * transcription or cleanup worker touches this state. Each 16 ms hop uses two fixed-size FFTs;
 * squared sine windows sum to one, so neither a partial hop nor an edge shifts a sample.
 * No speech decision: even a sustained voice mistaken for noise retains at least half amplitude.
 */
internal class GentleDenoiser : MicDenoiser {
    private val block = ShortArray(SIZE)
    private val overlap = DoubleArray(HOP)
    private val real = DoubleArray(SIZE)
    private val imag = DoubleArray(SIZE)
    private val power = DoubleArray(HOP + 1)
    private val floor = DoubleArray(HOP + 1)
    private val gain = DoubleArray(HOP + 1) { 1.0 }
    private var buffered = 0
    private var primed = false
    private var learned = false

    override fun process(samples: ShortArray): ShortArray {
        val hops = (buffered + samples.size) / HOP
        val output = ShortArray((hops - if (primed) 0 else 1).coerceAtLeast(0) * HOP)
        var offset = 0
        var written = 0
        while (offset < samples.size) {
            val take = minOf(HOP - buffered, samples.size - offset)
            samples.copyInto(block, HOP + buffered, offset, offset + take)
            offset += take
            buffered += take
            if (buffered == HOP) {
                step(output, written)
                if (primed) written += HOP
                primed = true
            }
        }
        return output
    }

    override fun finish(): ShortArray {
        val remaining = buffered + if (primed) HOP else 0
        val padded = process(ShortArray(SIZE - buffered))
        return padded.copyOf(remaining)
    }

    private fun step(output: ShortArray, offset: Int) {
        for (i in block.indices) {
            real[i] = block[i] * window[i]
            imag[i] = 0.0
        }
        transform(inverse = false)
        attenuate()
        transform(inverse = true)
        for (i in 0 until HOP) {
            if (primed) {
                val sample = overlap[i] + real[i] * window[i] / SIZE
                output[offset + i] = sample.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            overlap[i] = real[i + HOP] * window[i + HOP] / SIZE
            block[i] = block[i + HOP]
        }
        buffered = 0
    }

    /** Track persistent energy slowly upward and quickly downward, with a fast release for onsets. */
    private fun attenuate() {
        if (!primed) return
        for (k in power.indices) {
            val energy = real[k] * real[k] + imag[k] * imag[k]
            power[k] += (energy - power[k]) * if (learned) 0.42 else 1.0
        }
        for (k in power.indices) {
            val energy = (power[maxOf(k - 1, 0)] + 2 * power[k] + power[minOf(k + 1, HOP)]) * 0.25
            val rate = when {
                !learned -> 1.0
                energy < floor[k] -> 0.2
                else -> 0.004
            }
            floor[k] += rate * (energy - floor[k])
            val target = (1.0 - 0.72 * floor[k] / (energy + 1.0)).coerceIn(0.52, 1.0)
            gain[k] += (target - gain[k]) * if (target > gain[k]) 0.85 else 0.22
        }
        for (k in real.indices) {
            val factor = gain[minOf(k, SIZE - k)]
            real[k] *= factor
            imag[k] *= factor
        }
        learned = true
    }

    /** Iterative radix-2 transform. Inverse normalization is folded into the synthesis window. */
    private fun transform(inverse: Boolean) {
        for (i in real.indices) {
            val j = reversed[i]
            if (j <= i) continue
            val r = real[j]
            val im = imag[j]
            real[j] = real[i]
            imag[j] = imag[i]
            real[i] = r
            imag[i] = im
        }
        var half = 1
        while (half < SIZE) {
            for (start in 0 until SIZE step half * 2) {
                butterflies(start, half, inverse)
            }
            half *= 2
        }
    }

    private fun butterflies(start: Int, half: Int, inverse: Boolean) {
        val stride = HOP / half
        for (i in start until start + half) {
            val j = i + half
            val index = (i - start) * stride
            val c = cosine[index]
            val s = if (inverse) sine[index] else -sine[index]
            val r = real[j] * c - imag[j] * s
            val im = real[j] * s + imag[j] * c
            real[j] = real[i] - r
            imag[j] = imag[i] - im
            real[i] += r
            imag[i] += im
        }
    }

    private companion object {
        const val BITS = 9
        const val SIZE = 1 shl BITS
        const val HOP = SIZE / 2
        val reversed = IntArray(SIZE) { Integer.reverse(it) ushr (32 - BITS) }
        val window = DoubleArray(SIZE) { sin(PI * (it + 0.5) / SIZE) }
        val cosine = DoubleArray(HOP) { cos(2 * PI * it / SIZE) }
        val sine = DoubleArray(HOP) { sin(2 * PI * it / SIZE) }
    }
}
