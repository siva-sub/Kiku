package com.kiku.ml.speech

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer

/** One variable-length waveform graph on the serialized replay worker. Close waits for inference. */
internal abstract class ShortSeparator(model: File) : SpeechSeparator {
    private var closed = false
    private val session = lazy {
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            // VAD turns vary in length. Do not retain a high-water arena or cache per-shape patterns.
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            env.createSession(model.absolutePath, options)
        }
    }

    /** Two normalized tracks on the original clock, or none to request a retry of the untouched mix. */
    @Synchronized
    final override fun separate(samples: FloatArray): List<FloatArray> {
        check(!closed) { "Separator is closed" }
        if (samples.size !in SUPPORTED || samples.any { it !in -1f..1f }) return emptyList()
        if (samples.all { it == 0f }) return emptyList()
        return split(samples)
    }

    protected abstract fun split(samples: FloatArray): List<FloatArray>

    protected fun infer(
        input: FloatArray, outputShape: LongArray, decode: (FloatBuffer) -> List<FloatArray>
    ): List<FloatArray> {
        val shape = longArrayOf(1, input.size.toLong())
        OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), FloatBuffer.wrap(input), shape).use { tensor ->
            session.value.run(mapOf("mixture" to tensor)).use { outputs ->
                val value = outputs.get("sources").orElse(null) as? OnnxTensor ?: return emptyList()
                if (value.info.type != OnnxJavaType.FLOAT || !value.info.shape.contentEquals(outputShape)) {
                    return emptyList()
                }
                return decode(value.floatBuffer)
            }
        }
    }

    @Synchronized
    final override fun close() {
        if (closed) return
        closed = true
        if (session.isInitialized()) session.value.close()
    }

    companion object {
        // Replay needs 500 ms of voiced PCM per source. Cap native activations at four seconds.
        val SUPPORTED = 8_000..4 * 16_000
    }
}
