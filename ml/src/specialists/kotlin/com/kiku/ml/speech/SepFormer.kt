package com.kiku.ml.speech

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * SpeechBrain SepFormer wsj0-2mix, int8 CPU export checked 2026-12-18:
 * https://huggingface.co/dellusional/sepformer-wsj02mix-int8-onnx/tree/183c54cd3d3b791a8acb7fc1defb83106865f26b
 *
 * Synchronous on the calling replay worker. Run only one fixed 2 s window at a time on two ORT CPU
 * threads: attention scratch space grows with duration and the native arena retains its high-water mark.
 * Closing waits for any in-flight separation before releasing the session.
 */
class SepFormer(model: File) : SpeechSeparator {
    private val environment = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        environment.createSession(model.absolutePath, options)
    }

    /**
     * Split up to 12 s of normalized 16 kHz mono PCM into two equal-length streams in arbitrary order.
     * Returns no streams on silence, a degenerate prediction, or an ambiguous speaker permutation.
     * This model assumes overlap; a successful split is not evidence that two people spoke.
     */
    @Synchronized
    override fun separate(samples: FloatArray): List<FloatArray> {
        val active = checkNotNull(session) { "SepFormer session is closed" }
        require(samples.size in 1..12 * 16_000) { "Expected up to 12 s of speech" }
        require(samples.all { it in -1f..1f }) { "Expected normalized finite PCM" }
        val mix = HalfBandResampler.downsample(samples)
        val separated = SeparationBuffer(mix)
        // Distribute the overlap evenly to avoid a short, poorly anchored final prediction.
        val span = (mix.size - WINDOW).coerceAtLeast(0)
        val hops = (span + MAX_HOP - 1) / MAX_HOP
        for (i in 0..hops) {
            val start = i * span / maxOf(1, hops)
            val window = FloatArray(WINDOW)
            mix.copyInto(window, 0, start, minOf(start + WINDOW, mix.size))
            if (window.all { it == 0f }) return emptyList()
            if (!infer(active, window, separated, start)) return emptyList()
        }
        return separated.restore(samples.size)
    }

    private fun infer(active: OrtSession, window: FloatArray, buffer: SeparationBuffer, start: Int): Boolean {
        val shape = longArrayOf(1, WINDOW.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(window), shape).use { input ->
            active.run(mapOf("mix" to input)).use { results ->
                val output = results.get("streams").orElse(null) as? OnnxTensor ?: error("Missing SepFormer streams")
                check(output.info.type == OnnxJavaType.FLOAT &&
                    output.info.shape.contentEquals(longArrayOf(1, WINDOW.toLong(), 2))) { "Invalid SepFormer output" }
                return buffer.append(start, output.floatBuffer)
            }
        }
    }

    @Synchronized
    override fun close() {
        session?.close()
        session = null
    }

    private companion object {
        const val WINDOW = 2 * 8_000
        const val MAX_HOP = WINDOW - 4_000
    }
}

/** One bounded 8 kHz mixture on the replay worker. No state or speaker order survives a call. */
internal class SeparationBuffer(private val mix: FloatArray) {
    private val first = FloatArray(mix.size)
    private val second = FloatArray(mix.size)
    private var end = 0

    /** Align a time-major, interleaved graph prediction with the previous one before crossfading. */
    fun append(start: Int, streams: FloatBuffer): Boolean {
        val size = minOf(streams.remaining() / 2, mix.size - start)
        val a = FloatArray(size) { streams[2 * it] }
        val b = FloatArray(size) { streams[2 * it + 1] }
        if (!restoreScale(start, a, b)) return false
        val agreement = if (end == 0) 1.0 else agreement(start, a, b)
        if (abs(agreement) < MIN_OVERLAP_COSINE) return false
        blend(first, if (agreement > 0) a else b, start)
        blend(second, if (agreement > 0) b else a, start)
        end = start + size
        return true
    }

    // The graph estimates have arbitrary gain and can have opposite polarities. Fit both signed
    // gains jointly to the original mixture, rejecting silence and nearly collinear predictions.
    private fun restoreScale(start: Int, a: FloatArray, b: FloatArray): Boolean {
        var aa = 0.0
        var ab = 0.0
        var bb = 0.0
        var am = 0.0
        var bm = 0.0
        var mm = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            val m = mix[start + i].toDouble()
            aa += x * x
            ab += x * y
            bb += y * y
            am += x * m
            bm += y * m
            mm += m * m
        }
        val determinant = aa * bb - ab * ab
        val floor = MIN_POWER * a.size
        if (!determinant.isFinite() || determinant <= 0.01 * aa * bb || minOf(aa, bb, mm) <= floor) return false
        val gainA = (am * bb - bm * ab) / determinant
        val gainB = (bm * aa - am * ab) / determinant
        if (minOf(aa * gainA * gainA, bb * gainB * gainB) <= floor) return false
        if (am * gainA + bm * gainB < MIN_EXPLAINED_POWER * mm) return false
        for (i in a.indices) {
            a[i] = (a[i] * gainA).toFloat()
            b[i] = (b[i] * gainB).toFloat()
        }
        return true
    }

    // Exchanging sources negates the difference waveform. Its signed cosine identifies the better
    // permutation without treating energy shared by both estimates as identity evidence.
    private fun agreement(start: Int, a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var xx = 0.0
        var yy = 0.0
        for (i in start until end) {
            val x = first[i].toDouble() - second[i]
            val y = a[i - start].toDouble() - b[i - start]
            dot += x * y
            xx += x * x
            yy += y * y
        }
        if (minOf(xx, yy) <= MIN_POWER * (end - start)) return 0.0
        return dot / sqrt(xx * yy)
    }

    private fun blend(target: FloatArray, source: FloatArray, start: Int) {
        val overlap = end - start
        for (i in 0 until overlap) {
            val weight = (i + 1f) / (overlap + 1)
            target[start + i] = (1 - weight) * target[start + i] + weight * source[i]
        }
        source.copyInto(target, end, overlap)
    }

    /** Restore the input length, attenuating both streams equally if interpolation would clip. */
    fun restore(length: Int): List<FloatArray> {
        val sources = listOf(first, second).map { HalfBandResampler.upsample(it, length) }
        val peak = sources.maxOf { source -> source.maxOf { abs(it) } }
        if (!peak.isFinite() || peak == 0f) return emptyList()
        if (peak > 1f) {
            for (source in sources) {
                for (i in source.indices) source[i] /= peak
            }
        }
        return sources
    }

    private companion object {
        // Conservative fallback thresholds, not calibrated probabilities of overlap or speaker identity.
        const val MIN_OVERLAP_COSINE = 0.6
        const val MIN_EXPLAINED_POWER = 0.75
        const val MIN_POWER = 1e-10 // -100 dBFS RMS, below one PCM16 quantization step.
    }
}
