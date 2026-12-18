package com.kiku.pipeline.diarize

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Kaldi-compatible 80-bin log-mel filterbank, the front end WeSpeaker's ResNet34 embedding model expects.
 *
 * WeSpeaker's public recipe uses `compute-fbank-feats` with 16 kHz, 25 ms frames, 10 ms shift, Povey window,
 * 0.97 pre-emphasis, DC removal and 80 mel bins. This is a pure JVM implementation so the embedding adapter's
 * input contract is testable without LiteRT or a model. The numbers are unvalidated against a real WeSpeaker
 * checkpoint until the instrumented test is run with externally provisioned weights; the adapter never falls
 * back to an energy or synthetic embedding when that contract is wrong — it fails.
 */
object KaldiFbank {

    /** Kaldi's default is Povey; WeSpeaker's LiteRT card specifies Hamming. */
    enum class Window { POVEY, HAMMING }

    const val SAMPLE_RATE = 16_000
    const val FRAME_LENGTH = 400
    const val FRAME_SHIFT = 160
    const val FFT_SIZE = 512
    const val MEL_BINS = 80
    const val LOW_FREQ_HZ = 20.0
    const val HIGH_FREQ_HZ = 7_600.0
    const val PRE_EMPHASIS = 0.97
    private const val LOG_FLOOR = 1e-10

    /** Frames available in [sampleCount] samples; short audio has none rather than a padded frame. */
    fun frameCount(sampleCount: Int): Int =
        if (sampleCount < FRAME_LENGTH) 0 else 1 + (sampleCount - FRAME_LENGTH) / FRAME_SHIFT

    /** Returns `frames x 80` log-mel energies. The caller chooses the tensor layout the model expects. */
    fun compute(samples: FloatArray, windowType: Window = Window.POVEY): Array<FloatArray> {
        val frames = frameCount(samples.size)
        if (frames == 0) return emptyArray()
        val filters = melFilters
        val window = when (windowType) { Window.POVEY -> poveyWindow; Window.HAMMING -> hammingWindow }
        val out = Array(frames) { FloatArray(MEL_BINS) }
        val real = DoubleArray(FFT_SIZE)
        val imag = DoubleArray(FFT_SIZE)
        val frame = DoubleArray(FRAME_LENGTH)
        for (t in 0 until frames) {
            computeFrame(samples, t * FRAME_SHIFT, filters, window, frame, real, imag, out[t])
        }
        return out
    }

    private fun computeFrame(
        samples: FloatArray,
        offset: Int,
        filters: Array<DoubleArray>,
        window: DoubleArray,
        frame: DoubleArray,
        real: DoubleArray,
        imag: DoubleArray,
        out: FloatArray
    ) {
        var mean = 0.0
        for (i in 0 until FRAME_LENGTH) mean += samples[offset + i]
        mean /= FRAME_LENGTH
        for (i in 0 until FRAME_LENGTH) frame[i] = samples[offset + i] - mean
        // Kaldi pre-emphasises after DC removal; frame[0] has no predecessor in this frame.
        for (i in FRAME_LENGTH - 1 downTo 1) frame[i] -= PRE_EMPHASIS * frame[i - 1]
        for (i in 0 until FRAME_LENGTH) real[i] = frame[i] * window[i]
        for (i in FRAME_LENGTH until FFT_SIZE) real[i] = 0.0
        imag.fill(0.0)
        fft(real, imag)
        for (bin in 0 until MEL_BINS) {
            var energy = 0.0
            val filter = filters[bin]
            for (k in filter.indices) {
                if (filter[k] != 0.0) energy += filter[k] * (real[k] * real[k] + imag[k] * imag[k])
            }
            out[bin] = ln(energy.coerceAtLeast(LOG_FLOOR)).toFloat()
        }
    }

    private val poveyWindow: DoubleArray by lazy {
        DoubleArray(FRAME_LENGTH) { n ->
            (0.5 - 0.5 * cos(2.0 * PI * n / (FRAME_LENGTH - 1))).pow(0.85)
        }
    }

    private val hammingWindow: DoubleArray by lazy {
        DoubleArray(FRAME_LENGTH) { n ->
            0.54 - 0.46 * cos(2.0 * PI * n / (FRAME_LENGTH - 1))
        }
    }

    private val melFilters: Array<DoubleArray> by lazy {
        val bins = FFT_SIZE / 2 + 1
        val lowMel = mel(LOW_FREQ_HZ)
        val highMel = mel(HIGH_FREQ_HZ)
        val points = DoubleArray(MEL_BINS + 2) { i ->
            inverseMel(lowMel + (highMel - lowMel) * i / (MEL_BINS + 1))
        }
        val binWidth = SAMPLE_RATE.toDouble() / FFT_SIZE
        Array(MEL_BINS) { index ->
            val left = points[index]
            val centre = points[index + 1]
            val right = points[index + 2]
            DoubleArray(bins) { bin ->
                val hz = bin * binWidth
                when {
                    hz <= left || hz >= right -> 0.0
                    hz <= centre -> (hz - left) / (centre - left)
                    else -> (right - hz) / (right - centre)
                }
            }
        }
    }

    private fun mel(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)

    private fun inverseMel(value: Double): Double = 700.0 * (exp(value / 1127.0) - 1.0)

    /** In-place radix-2 Cooley-Tukey FFT; [FFT_SIZE] is a power of two. */
    private fun fft(real: DoubleArray, imag: DoubleArray) {
        val n = real.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr
                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }
        var length = 2
        while (length <= n) {
            val angle = -2.0 * PI / length
            val wLengthReal = cos(angle)
            val wLengthImag = sin(angle)
            var start = 0
            while (start < n) {
                var wReal = 1.0
                var wImag = 0.0
                for (k in 0 until length / 2) {
                    val even = start + k
                    val odd = even + length / 2
                    val oddReal = real[odd] * wReal - imag[odd] * wImag
                    val oddImag = real[odd] * wImag + imag[odd] * wReal
                    real[odd] = real[even] - oddReal
                    imag[odd] = imag[even] - oddImag
                    real[even] += oddReal
                    imag[even] += oddImag
                    val nextReal = wReal * wLengthReal - wImag * wLengthImag
                    wImag = wReal * wLengthImag + wImag * wLengthReal
                    wReal = nextReal
                }
                start += length
            }
            length = length shl 1
        }
    }
}
