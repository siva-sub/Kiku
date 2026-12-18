package com.kiku.ml.acoustic

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.google.gson.JsonParser
import java.io.File
import java.io.Reader
import java.nio.FloatBuffer

private const val FEATURES = 768

/** Verified emotion2vec+ Base JSON linear projection. Class index order is part of the contract. */
internal class ExpressionHead(reader: Reader) {
    private val weights: List<FloatArray>
    private val bias: FloatArray

    init {
        val json = JsonParser.parseReader(reader).asJsonObject
        require(json.getAsJsonArray("labels").map { it.asString } == expressionLabels)
        weights = json.getAsJsonArray("weight").map { row ->
            val cols = row.asJsonArray
            require(cols.size() == FEATURES)
            FloatArray(FEATURES) { cols[it].asFloat.also { x -> require(x.isFinite()) } }
        }
        val offsets = json.getAsJsonArray("bias")
        require(weights.size == expressionLabels.size && offsets.size() == weights.size)
        bias = FloatArray(weights.size) { offsets[it].asFloat.also { x -> require(x.isFinite()) } }
    }

    fun logits(values: FloatBuffer): FloatArray {
        val frames = values.remaining() / FEATURES
        require(frames > 0 && values.remaining() == frames * FEATURES)
        val pooled = FloatArray(FEATURES)
        repeat(frames) { for (i in pooled.indices) pooled[i] += values.get() }
        for (i in pooled.indices) pooled[i] /= frames.toFloat()
        return FloatArray(weights.size) { label ->
            var score = bias[label]
            for (i in pooled.indices) score += weights[label][i] * pooled[i]
            require(score.isFinite())
            score
        }
    }
}

/** One ORT CPU thread; run only on a bounded excerpt after ASR. See hf-acoustic-models.md (2026-12-18). */
internal fun openExpressionModel(graph: File, head: File): AcousticModel {
    val projection = head.bufferedReader().use { ExpressionHead(it) }
    val env = OrtEnvironment.getEnvironment()
    val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        options.setInterOpNumThreads(1)
        env.createSession(graph.absolutePath, options)
    }
    return object : AcousticModel {
        override fun predict(pcm: FloatArray): FloatArray {
            val shape = longArrayOf(1, pcm.size.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm), shape).use { input ->
                session.run(mapOf("input" to input)).use { outputs ->
                    val tensor = outputs.get("output").orElse(null) as? OnnxTensor ?: error("Missing features")
                    val size = tensor.info.shape
                    require(size.size == 3 && size[0] == 1L && size[2] == FEATURES.toLong())
                    return projection.logits(tensor.floatBuffer)
                }
            }
        }

        override fun close() = session.close()
    }
}
