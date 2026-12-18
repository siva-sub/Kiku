package com.kiku.ml.speech

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * 16 kHz SpeechBrain Fbank for [EcapaLanguageId]. Sentence mean normalization is in the graph.
 * Filter construction: https://github.com/speechbrain/speechbrain/blob/v1.0.3/speechbrain/processing/features.py
 */
internal object SpeechBrainFbank {
    const val BINS = 60
    private const val FFT = 400
    private const val HOP = 160
    private const val BIN_HZ = 16_000.0 / FFT

    private val cosine = DoubleArray(FFT) { cos(-2.0 * PI * it / FFT) }
    private val sine = DoubleArray(FFT) { sin(-2.0 * PI * it / FFT) }
    private val hamming = DoubleArray(FFT) { 0.54 - 0.46 * cosine[it] }
    private val filters = makeFilters()

    /** Flat frame-major [BINS]-wide tensor, including centered zero-padded frames at both ends. */
    fun compute(samples: FloatArray): FloatArray {
        val frames = 1 + samples.size / HOP
        val features = FloatArray(frames * BINS)
        val spectrum = Spectrum()
        val scratch = Spectrum()
        val power = DoubleArray(FFT / 2 + 1)
        var peak = -100f
        for (frame in 0 until frames) {
            val start = frame * HOP - FFT / 2
            for (i in 0 until FFT) {
                val index = start + i
                spectrum.real[i] = if (index in samples.indices) samples[index] * hamming[i] else 0.0
            }
            spectrum.imag.fill(0.0)
            // 400 = 4 × 4 × 5 × 5. Padding to a power of two would change the frequency grid.
            spectrum.stage(scratch, size = 4, radix = 4)
            scratch.stage(spectrum, size = 16, radix = 4)
            spectrum.stage(scratch, size = 80, radix = 5)
            scratch.stage(spectrum, size = FFT, radix = 5)
            for (bin in power.indices) {
                val re = spectrum.real[bin]
                val im = spectrum.imag[bin]
                power[bin] = re * re + im * im
            }
            for (band in filters.indices) {
                val db = filters[band].decibels(power)
                features[frame * BINS + band] = db
                peak = maxOf(peak, db)
            }
        }
        val floor = peak - 80f
        for (i in features.indices) features[i] = maxOf(features[i], floor)
        return features
    }

    private class Filter(private val first: Int, private val weights: DoubleArray) {
        fun decibels(power: DoubleArray): Float {
            var energy = 0.0
            for (i in weights.indices) energy += power[first + i] * weights[i]
            return (10.0 * log10(maxOf(energy, 1e-10))).toFloat()
        }
    }

    private fun makeFilters(): Array<Filter> {
        val melStep = 2595.0 * log10(1.0 + 8000.0 / 700.0) / (BINS + 1)
        val hz = DoubleArray(BINS + 2) { 700.0 * (10.0.pow(it * melStep / 2595.0) - 1.0) }
        return Array(BINS) { band ->
            val center = hz[band + 1]
            // Unlike Kaldi, SpeechBrain uses the left spacing for BOTH slopes in linear Hz.
            val width = center - hz[band]
            val first = (hz[band] / BIN_HZ).toInt()
            val last = ((center + width) / BIN_HZ).toInt()
            Filter(first, DoubleArray(last - first + 1) { i ->
                maxOf(0.0, 1.0 - abs((first + i) * BIN_HZ - center) / width)
            })
        }
    }

    private class Spectrum {
        val real = DoubleArray(FFT)
        val imag = DoubleArray(FFT)

        /** Stockham FFT: merge [radix] interleaved subtransforms into each [size]-point transform. */
        fun stage(out: Spectrum, size: Int, radix: Int) {
            val stride = FFT / size
            val subSize = size / radix
            for (k in 0 until size) {
                val source = (k % subSize) * stride * radix
                val target = k * stride
                for (offset in 0 until stride) {
                    var re = real[source + offset]
                    var im = imag[source + offset]
                    for (part in 1 until radix) {
                        val i = source + offset + part * stride
                        val phase = target * part % FFT
                        re += real[i] * cosine[phase] - imag[i] * sine[phase]
                        im += real[i] * sine[phase] + imag[i] * cosine[phase]
                    }
                    out.real[target + offset] = re
                    out.imag[target + offset] = im
                }
            }
        }
    }
}
