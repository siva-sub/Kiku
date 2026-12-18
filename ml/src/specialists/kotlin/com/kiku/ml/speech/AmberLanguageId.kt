package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.kiku.pipeline.asr.SpokenLanguageId
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.ln

/** One bounded, voiced 16 kHz window per uncertain speaker, on the ordered replay worker only. */
internal class AmberLanguageId(graph: File, config: File) : SpokenLanguageId {
    private val codes = JSONObject(config.readText()).getJSONArray("labels").let { labels ->
        require(labels.length() == 107)
        List(labels.length()) { labels.getString(it) }.also { require(it.distinct().size == it.size) }
    }
    private val environment = OrtEnvironment.getEnvironment()
    private val model = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        environment.createSession(graph.absolutePath, options)
    }

    override fun scores(samples: FloatArray): Map<String, Double> {
        require(samples.size in 24_000..64_000 && samples.all { it.isFinite() })
        val length = samples.size.toLong()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), longArrayOf(1, length)).use { audio ->
            OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(length)), longArrayOf(1)).use { size ->
                model.run(mapOf("audio" to audio, "audio_len" to size)).use { output ->
                    val logits = (output[0] as OnnxTensor).floatBuffer
                    check(logits.remaining() == codes.size)
                    val scores = codes.associateWith { logits.get().toDouble().also { check(it.isFinite()) } }
                    val best = scores.values.max()
                    val normalizer = best + ln(scores.values.sumOf { exp(it - best) })
                    return scores.mapValues { it.value - normalizer }
                }
            }
        }
    }

    override fun close() = model.close()
}
