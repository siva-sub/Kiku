package com.kiku.ml.speech

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Single instrumentation thread, one fixed overlap per instance. No frame allocations. */
internal class HarmoDsp(private val mix: FloatArray) {
    private val padded = FloatArray(LEFT + ((mix.size + HOP - 1) / HOP) * HOP + DELAY)
        .also { mix.copyInto(it, LEFT) }
    val frames = (padded.size - FFT) / HOP + 1
    private val correction = DoubleArray(padded.size)
    private val cosine = DoubleArray(FFT) { cos(2 * PI * it / FFT) }
    private val sine = DoubleArray(FFT) { sin(2 * PI * it / FFT) }
    private val window = DoubleArray(FFT) { 0.5 - 0.5 * cosine[it] }
    private val inputRe = DoubleArray(FFT)
    private val inputIm = DoubleArray(FFT)
    private val re = DoubleArray(FFT)
    private val im = DoubleArray(FFT)

    /** Unscaled, interleaved RFFT of a periodic Hann frame. */
    fun spectrum(frame: Int, bins: FloatArray) {
        for (i in window.indices) inputRe[i] = padded[frame * HOP + i] * window[i]
        inputIm.fill(0.0)
        fft(0, 1, 0, FFT)
        for (k in 0..FFT / 2) {
            bins[2 * k] = re[k].toFloat()
            bins[2 * k + 1] = im[k].toFloat()
        }
    }

    /** The model already accounts for two frames of lookahead; trim that delay only once. */
    fun applyDelta(frame: Int, bins: FloatArray) {
        // The real part of FFT(conjugate(spectrum)) / N is the inverse real transform.
        for (k in 0..FFT / 2) {
            inputRe[k] = bins[2 * k].toDouble()
            inputIm[k] = -bins[2 * k + 1].toDouble()
        }
        inputIm[0] = 0.0
        inputIm[FFT / 2] = 0.0
        for (k in 1 until FFT / 2) {
            inputRe[FFT - k] = inputRe[k]
            inputIm[FFT - k] = -inputIm[k]
        }
        fft(0, 1, 0, FFT)
        for (i in window.indices) correction[frame * HOP + i] += re[i] * window[i] / FFT
    }

    /** Four squared Hann windows sum to 1.5 at every retained sample. */
    fun finish(): FloatArray = FloatArray(mix.size) {
        val sample = mix[it] + correction[DELAY + it] / 1.5
        check(sample.isFinite())
        sample.coerceIn(-1.0, 1.0).toFloat()
    }

    // 640 = 2^7 * 5. Decimate into strided five-point DFTs, then combine contiguous halves.
    private fun fft(start: Int, stride: Int, out: Int, size: Int) {
        if (size == 5) {
            for (k in 0 until 5) {
                var r = 0.0
                var j = 0.0
                for (n in 0 until 5) {
                    val i = start + n * stride
                    val w = (n * k % 5) * stride
                    r += inputRe[i] * cosine[w] + inputIm[i] * sine[w]
                    j += inputIm[i] * cosine[w] - inputRe[i] * sine[w]
                }
                re[out + k] = r
                im[out + k] = j
            }
            return
        }
        val half = size / 2
        fft(start, 2 * stride, out, half)
        fft(start + stride, 2 * stride, out + half, half)
        for (k in 0 until half) {
            val even = out + k
            val odd = even + half
            val w = k * stride
            val r = re[odd] * cosine[w] + im[odd] * sine[w]
            val j = im[odd] * cosine[w] - re[odd] * sine[w]
            re[odd] = re[even] - r
            im[odd] = im[even] - j
            re[even] += r
            im[even] += j
        }
    }

    private companion object {
        const val FFT = 640
        const val HOP = 160
        const val LEFT = FFT - HOP
        const val DELAY = LEFT + 2 * HOP
    }
}
