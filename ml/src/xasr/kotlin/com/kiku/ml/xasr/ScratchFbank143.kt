package com.kiku.ml.xasr

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Scratch training's Lhotse 1.33.0 `Fbank(FbankConfig(num_filters=80))` for mono 16 kHz
 * normalized float PCM (`scripts/train_scratch_asr132.py`). No rescaling or resampling.
 * Call synchronously on one stream owner thread. Retains at most 399 samples of overlap plus
 * fixed transform scratch; work and returned rows scale only with the current packet.
 * This portable FFT follows the recipe but is not bitwise equivalent to Torch's CPU FFT.
 */
internal class ScratchFbank143 {
    private val overlap = FloatArray(WINDOW - 1)
    private val real = DoubleArray(FFT_SIZE)
    private val imag = DoubleArray(FFT_SIZE)
    private val power = FloatArray(FFT_SIZE / 2)
    private var received = 0L
    private var produced = 0L
    private var closed = false

    var bufferedSamples = 0
        private set

    /** Returns new right-complete rows in order. Neither incoming samples nor returned rows are borrowed. */
    fun push(samples: FloatArray): Array<FloatArray> {
        check(!closed) { "Reset before pushing PCM after FBANK finish" }
        require(samples.all(Float::isFinite)) { "Expected finite PCM samples" }
        if (samples.isEmpty()) return emptyArray()

        val end = received + samples.size
        val stable = if (end < RIGHT) 0L else (end - RIGHT) / HOP + 1
        val rows = rowsUntil(stable, end, samples)
        keepOverlap(samples, end, stable)
        received = end
        produced = stable
        return rows
    }

    /** Flushes reflected right-edge rows once; 80–139 samples cannot fill a Lhotse window. */
    fun finish(): Array<FloatArray> {
        if (closed) return emptyArray()
        closed = true
        val total = (received + HOP / 2) / HOP
        return try {
            require(total == 0L || received >= RIGHT / 2) { "Reflected FBANK needs at least 140 samples" }
            rowsUntil(total, received, NO_PCM)
        } finally {
            clearBuffers()
        }
    }

    /** Discards signal state and reopens the frontend at the start of a new waveform. */
    fun reset() {
        clearBuffers()
        received = 0
        produced = 0
        closed = false
    }

    private fun keepOverlap(packet: FloatArray, end: Long, stable: Long) {
        val start = maxOf(0L, stable * HOP - LEFT)
        val retained = maxOf(0L, received - start).toInt()
        val packetStart = maxOf(0L, start - received).toInt()
        val count = (end - start).toInt()
        overlap.copyInto(overlap, startIndex = bufferedSamples - retained, endIndex = bufferedSamples)
        packet.copyInto(overlap, destinationOffset = retained, startIndex = packetStart)
        if (count < bufferedSamples) overlap.fill(0f, count, bufferedSamples)
        bufferedSamples = count
    }

    private fun clearBuffers() {
        overlap.fill(0f)
        real.fill(0.0)
        imag.fill(0.0)
        power.fill(0f)
        bufferedSamples = 0
    }

    private fun rowsUntil(count: Long, end: Long, packet: FloatArray): Array<FloatArray> =
        Array((count - produced).toInt()) { frame((produced + it) * HOP - LEFT, end, packet) }

    private fun sampleAt(index: Long, end: Long, packet: FloatArray): Float {
        // Lhotse includes each edge sample in the reflected pad. Live windows never ask for the right pad.
        val sample = when {
            index < 0 -> -1 - index
            index >= end -> end - 1 - (index - end)
            else -> index
        }
        val offset = sample - received
        return if (offset < 0) overlap[bufferedSamples + offset.toInt()] else packet[offset.toInt()]
    }

    private fun frame(start: Long, end: Long, packet: FloatArray): FloatArray {
        var sum = 0.0
        for (i in 0 until WINDOW) {
            val x = sampleAt(start + i, end, packet).toDouble()
            real[bitReversed[i]] = x
            sum += x
        }
        val mean = (sum / WINDOW).toFloat()
        var previous = real[0].toFloat() - mean
        for (i in 0 until WINDOW) {
            val slot = bitReversed[i]
            val current = real[slot].toFloat() - mean
            real[slot] = ((current - PREEMPHASIS * previous) * povey[i]).toDouble()
            previous = current
        }
        for (i in WINDOW until FFT_SIZE) real[bitReversed[i]] = 0.0
        imag.fill(0.0)
        fft()
        for (i in power.indices) {
            val re = real[i].toFloat().toDouble()
            val im = imag[i].toFloat().toDouble()
            val magnitude = sqrt(re * re + im * im).toFloat()
            power[i] = magnitude * magnitude
        }
        return FloatArray(MEL_BINS) { i -> filters[i].logEnergy(power) }
    }

    private fun fft() {
        var half = 1
        while (half < FFT_SIZE) {
            val width = half shl 1
            for (block in 0 until FFT_SIZE step width) {
                for (offset in 0 until half) {
                    val a = block + offset
                    val b = a + half
                    val k = offset * (FFT_SIZE / width)
                    val r = real[b] * twiddleCos[k] - imag[b] * twiddleSin[k]
                    val j = real[b] * twiddleSin[k] + imag[b] * twiddleCos[k]
                    real[b] = real[a] - r
                    imag[b] = imag[a] - j
                    real[a] += r
                    imag[a] += j
                }
            }
            half = width
        }
    }

    private class MelFilter(private val firstBin: Int, private val weights: FloatArray) {
        fun logEnergy(power: FloatArray): Float {
            var energy = 0.0
            for (i in weights.indices) energy += power[firstBin + i].toDouble() * weights[i]
            return ln(maxOf(FLOAT_EPSILON, energy.toFloat()))
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW = 400
        const val HOP = 160
        const val LEFT = (WINDOW - HOP) / 2
        const val RIGHT = WINDOW - LEFT
        const val FFT_SIZE = 512
        const val MEL_BINS = 80
        const val PREEMPHASIS = 0.97f
        // Mel power uses float32 epsilon. The configured raw-energy floor does not enter these features.
        const val FLOAT_EPSILON = 1.1920929e-7f
        val NO_PCM = FloatArray(0)

        val bitReversed = IntArray(FFT_SIZE) { Integer.reverse(it) ushr (Int.SIZE_BITS - 9) }
        val twiddleCos = DoubleArray(FFT_SIZE / 2) { cos(2 * PI * it / FFT_SIZE) }
        val twiddleSin = DoubleArray(FFT_SIZE / 2) { -sin(2 * PI * it / FFT_SIZE) }
        val povey = FloatArray(WINDOW) { i ->
            val phase = (2 * PI / (WINDOW - 1)).toFloat() * i
            ((1f - cos(phase).toFloat()) * 0.5f).pow(0.85f)
        }
        val filters = melFilters()

        private fun melFilters(): Array<MelFilter> {
            // Match TorchAudio-compatible scalar bounds and float32 triangles; Nyquist has zero weight.
            val low = 1127.0 * ln(1.0 + 20.0 / 700.0)
            val high = 1127.0 * ln(1.0 + (SAMPLE_RATE / 2 - 400.0) / 700.0)
            val step = ((high - low) / (MEL_BINS + 1)).toFloat()
            val packed = ByteBuffer.wrap(Base64.getMimeDecoder().decode(FFT_MEL)).order(ByteOrder.LITTLE_ENDIAN)
            val fftMel = FloatArray(FFT_SIZE / 2).also { packed.asFloatBuffer().get(it) }
            return Array(MEL_BINS) { i ->
                val left = low.toFloat() + i * step
                val center = low.toFloat() + (i + 1) * step
                val right = low.toFloat() + (i + 2) * step
                val first = fftMel.indexOfFirst { it > left }
                val last = fftMel.indexOfLast { it < right }
                MelFilter(first, FloatArray(last - first + 1) { j ->
                    val mel = fftMel[first + j]
                    minOf((mel - left) / (center - left), (right - mel) / (right - center))
                })
            }
        }

        // Lhotse 1.33.0 lin2mel((16000/512) * torch.arange(256)), NumPy 2.4.6 float32 LE.
        // The NumPy float32 log differs from JVM log at some bins. A one-ULP change at the foot
        // of a triangle can amplify to millinats. Pin the axis, not the redundant filter matrix.
        // SHA-256: 12a25fb0ab4cc1de2b73b886f1cd64f23ba84bf3446ed577fb66136cc8f49db6
        const val FFT_MEL = """
            AAAAABHjREJbxMBCjKYNQ2krOUP8EWNDAryFQxI8mUMkFaxDBVK+Q4b8z0OMHeFDML3xQ3HxAES1yghEhW0QRL7cF0QIGx9E2Som
            RHQOLUT4xzNEWVk6RG7EQETqCkdEYi5NRFwwU0Q2EllERtVeRMd6ZETgA2pEq3FvRC7FdERo/3lEPyF/RMsVgkSgj4REgv6GRNBi
            iUTlvItEGQ2ORLhTkEQXkZJEfMWURC7xlkRxFJlEhi+bRKxCnUQcTp9EDVKhRLhOo0RRRKVEBjOnRAsbqUSM/KpEtdesRLCsrkSl
            e7BEvUSyRBoItETlxbVEPn63REcxuUQg37pE6oe8RMIrvkTFyr9EDmXBRLv6wkTki8REpBjGRBGhx0RHJclEWaXKRF4hzERwmc1E
            nQ3PRP590ESm6tFEp1PTRBS51ET+GtZEe3nXRJXU2ERgLNpE7YDbREvS3ESIIN5EsmvfRNuz4EQN+eFEVzvjRMZ65ERot+VESfHm
            RHMo6ETzXOlE147qRCi+60Ty6uxEPhXuRBg970SJYvBEm4XxRFqm8kTOxPNE/+D0RPj69UTBEvdEYij4ROU7+URQTfpErVz7RARq
            /ERadf1Eun7+RCmG/0TYRQBFqscARY5IAUWJyAFFnEcCRczFAkUbQwNFjb8DRSU7BEXltQRF0S8FReqoBUU2IQZFtZgGRWsPB0VZ
            hQdFhfoHRe5uCEWY4ghFhVUJRbjHCUUzOQpF+KkKRQoaC0VriQtFHfgLRSJmDEV80wxFLEANRTesDUWdFw5FYYIORYPsDkUFVg9F
            7L4PRTYnEEXnjhBFAfYQRYRcEUVzwhFF0CcSRZqMEkXW8BJFhFQTRaa3E0U9GhRFTHwURdHdFEXRPhVFS58VRUL/FUW4XhZFrL0W
            RSIcF0UZehdFk9cXRZM0GEUXkRhFJO0YRblIGUXWoxlFfv4ZRbNYGkV1shpFxQsbRaRkG0UTvRtFFBUcRahsHEXPwxxFixodRd1w
            HUXFxh1FRRweRV5xHkURxh5FXRofRUZuH0XMwR9F7xQgRa9nIEUPuiBFEAwhRbBdIUX0riFF2f8hRWNQIkWRoCJFY/AiRdw/I0X7
            jiNFwt0jRTEsJEVJeiRFC8gkRXgVJUWQYiVFVK8lRcT7JUXiRyZFrZMmRSjfJkVTKidFLXUnRbi/J0X0CShF41MoRYWdKEXZ5ihF
            4i8pRZ94KUURwSlFOgkqRRhRKkWtmCpF+98qRf8mK0W9bStFNLQrRWX6K0VRQCxF94UsRVjLLEV1EC1FUFUtReeZLUU63i1FTCIu
            RR5mLkWtqS5F/OwuRQswL0Xaci9FarUvRbz3L0XPOTBFpHswRT29MEWY/jBFuD8xRQ==
        """
    }
}
