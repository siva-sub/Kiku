package com.kiku.ml.speech

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs

/**
 * Clean 16 kHz Conv-TasNet W8 (graph and output levels: docs/verification/hf-lightsep.md, 2026-12-18).
 * One synchronous pass on the replay worker, two ORT CPU threads. Only open on the first eligible
 * overlap; close waits for inference. Route longer turns intact to SepFormer rather than growing
 * activation memory or splicing windows whose speakers can swap and whose gains can change.
 */
internal class FastSeparator(model: File) : AutoCloseable {
    private var closed = false
    private val session = lazy {
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            // VAD turns vary in length. Do not retain a high-water arena or cache per-shape patterns.
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            env.createSession(model.absolutePath, options)
        }
    }

    /** Two normalized tracks on the original sample clock, or none to request the fallback. */
    @Synchronized
    fun separate(samples: FloatArray): List<FloatArray> {
        check(!closed) { "Fast separator is closed" }
        // The replay decoder needs at least 500 ms of voiced PCM per source.
        if (samples.size !in 8_000..4 * 16_000 || samples.any { it !in -1f..1f }) return emptyList()
        if (samples.all { it == 0f }) return emptyList()
        val active = session.value
        val length = padded(samples.size)
        val shape = longArrayOf(1, length.toLong())
        val input = FloatBuffer.wrap(samples.copyOf(length))
        OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), input, shape).use { tensor ->
            active.run(mapOf("mixture" to tensor)).use { outputs ->
                val value = outputs.get("sources").orElse(null) as? OnnxTensor ?: return emptyList()
                if (value.info.type != OnnxJavaType.FLOAT ||
                    !value.info.shape.contentEquals(longArrayOf(1, 2, length.toLong()))) return emptyList()
                return fastTracks(samples, value.floatBuffer)
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        if (session.isInitialized()) session.value.close()
    }
}

// Align only the inference input to the convolution stride.
private fun padded(size: Int) = (size + 15) / 16 * 16

/** Decode planar graph output on the replay worker. Raw peaks can exceed 400,000; use one shared gain. */
internal fun fastTracks(mix: FloatArray, raw: FloatBuffer): List<FloatArray> {
    val width = padded(mix.size)
    if (mix.isEmpty() || raw.remaining() != 2 * width) return emptyList()
    val tracks = List(2) { n -> FloatArray(mix.size) { raw[raw.position() + n * width + it] } }
    val peak = tracks.maxOf { track -> track.maxOf { abs(it) } }
    if (!peak.isFinite() || peak == 0f) return emptyList()
    for (track in tracks) {
        for (i in track.indices) track[i] = track[i] / peak * 0.8f
    }
    return if (explainsMix(mix, tracks[0], tracks[1])) tracks else emptyList()
}

// The graph may invert either voice. Require distinct non-DC signals and a sum or difference
// explaining most input power. These are fallback guards, not a detector or speaker assignment.
private fun explainsMix(mix: FloatArray, a: FloatArray, b: FloatArray): Boolean {
    val meanA = a.average()
    val meanB = b.average()
    val meanMix = mix.average()
    var aa = 0.0
    var ab = 0.0
    var bb = 0.0
    var am = 0.0
    var bm = 0.0
    var mm = 0.0
    for (i in mix.indices) {
        val x = a[i] - meanA
        val y = b[i] - meanB
        val m = mix[i] - meanMix
        aa += x * x
        ab += x * y
        bb += y * y
        am += x * m
        bm += y * m
        mm += m * m
    }
    if (minOf(aa, bb, mm) <= 1e-10 * mix.size || ab * ab >= 0.99 * aa * bb) return false
    return (am + bm) * (am + bm) >= 0.75 * mm * (aa + bb + 2 * ab) ||
        (am - bm) * (am - bm) >= 0.75 * mm * (aa + bb - 2 * ab)
}
