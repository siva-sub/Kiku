package com.kiku.ml.speech

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.kiku.pipeline.asr.SpokenLanguageId
import java.io.File
import java.nio.FloatBuffer

/**
 * VoxLingua107 ECAPA int8, checked 2026-12-18:
 * https://huggingface.co/doanhlt/cabin-lid-ecapa-voxlingua107-onnx/tree/44f3fb4facf01d97d1c3342807eaf15150b271d2
 *
 * Runs synchronously on the calling ASR worker, one buffered window at a time. One ORT thread leaves
 * CPU for capture and decoding. Closing waits for any in-flight inference before releasing native state.
 */
class EcapaLanguageId(model: File, labels: File) : SpokenLanguageId {
    private val codes = labels.readLines().map { it.substringBefore(':').trim() }.also { codes ->
        val languageCode = Regex("[a-z]{2,3}")
        require(codes.size == 107 && codes.distinct().size == codes.size && codes.all(languageCode::matches)) {
            "Expected 107 unique VoxLingua107 language codes in graph output order"
        }
    }
    private val environment = OrtEnvironment.getEnvironment()
    private var session: OrtSession? = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        environment.createSession(model.absolutePath, options)
    }

    /** Returns all language log probabilities for one 16 kHz mono window, without pairwise calibration. */
    @Synchronized
    override fun scores(samples: FloatArray): Map<String, Double> {
        val active = checkNotNull(session) { "Language identification session is closed" }
        // Reflection padding inside ECAPA needs at least five frames. The card caps utterances at 30 s.
        require(samples.size in 640..30 * 16_000) { "Expected 40 ms to 30 s of speech" }
        require(samples.all { it in -1f..1f }) { "Expected normalized finite PCM" }
        val features = SpeechBrainFbank.compute(samples)
        val bins = SpeechBrainFbank.BINS.toLong()
        val shape = longArrayOf(1, features.size / bins, bins)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), shape).use { input ->
            active.run(mapOf("fbank" to input)).use { results ->
                val output = results.get("logp").orElse(null) as? OnnxTensor ?: error("Missing ECAPA logp")
                check(output.info.type == OnnxJavaType.FLOAT &&
                    output.info.shape.contentEquals(longArrayOf(1, codes.size.toLong()))) { "Invalid ECAPA output" }
                val values = output.floatBuffer
                return codes.associateWith {
                    val logp = values.get().toDouble()
                    check(logp.isFinite() && logp <= 0.0) { "Invalid language log probability" }
                    logp
                }
            }
        }
    }

    @Synchronized
    override fun close() {
        session?.close()
        session = null
    }
}
