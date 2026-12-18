package com.kiku.ml.speech

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException

/**
 * One stream group on the ordered replay worker, with at most one 16 s window in flight.
 * The pinned BUT-FIT DiariZen Large S80 MD v2 export uses 3 ORT CPU threads (DiariZenPhoneTest,
 * 2026-12-18). See scripts/export_diarizen_probe.py and scripts/diarizen_pack.py for the graph contract.
 */
internal class DiariZenDetector(
    private val open: () -> Graph,
    private val warn: (String) -> Unit = {}
) : AutoCloseable {
    constructor(model: File, warn: (String) -> Unit = {}) : this({ OrtGraph(model) }, warn)

    interface Graph : AutoCloseable {
        fun logits(pcm: FloatArray): FloatBuffer
    }

    private var graph: Graph? = null
    private var disabled = false

    /** Raw frame-local powerset indices, or none to preserve the existing detector on failure. */
    fun detect(samples: FloatArray): IntArray {
        if (disabled || samples.size > SAMPLES || samples.any { it !in -1f..1f }) return IntArray(0)
        return guarded {
            val active = graph ?: open().also { graph = it }
            val pcm = if (samples.size == SAMPLES) samples else samples.copyOf(SAMPLES)
            winners(active.logits(pcm))
        } ?: run {
            // Never reload a broken graph or retain its native allocation for the rest of this stream.
            close()
            IntArray(0)
        }
    }

    private fun winners(scores: FloatBuffer): IntArray {
        check(scores.remaining() == FRAMES * CLASSES)
        return IntArray(FRAMES) {
            var best = Float.NEGATIVE_INFINITY
            var index = 0
            for (id in 0 until CLASSES) {
                val score = scores.get()
                check(score.isFinite())
                if (score > best) {
                    best = score
                    index = id
                }
            }
            index
        }
    }

    @Suppress("TooGenericExceptionCaught") // Optional JNI initialization, inference and release may each fail.
    private inline fun <T> guarded(block: () -> T): T? {
        try {
            return block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            warn("DiariZen unavailable (${failure.javaClass.simpleName})")
        } catch (failure: LinkageError) {
            warn("DiariZen unavailable (${failure.javaClass.simpleName})")
        }
        return null
    }

    override fun close() {
        disabled = true
        val active = graph ?: return
        graph = null
        guarded { active.close() }
    }

    private class OrtGraph(model: File) : Graph {
        private val environment = OrtEnvironment.getEnvironment()
        private val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(3)
            options.setInterOpNumThreads(1)
            // Do not retain the attention scratch space between turns.
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(false)
            environment.createSession(model.absolutePath, options)
        }

        override fun logits(pcm: FloatArray): FloatBuffer {
            val shape = longArrayOf(SAMPLES.toLong())
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(pcm), shape).use { input ->
                session.run(mapOf("pcm" to input)).use { result ->
                    val output = result.get("logits").orElse(null) as? OnnxTensor ?: error("Missing logits")
                    check(output.info.type == OnnxJavaType.FLOAT)
                    check(output.info.shape.contentEquals(longArrayOf(FRAMES.toLong(), CLASSES.toLong())))
                    return output.floatBuffer // ORT copies the data before the result is closed.
                }
            }
        }

        override fun close() = session.close()
    }

    private companion object {
        const val SAMPLES = 256_000
        const val FRAMES = 799
        const val CLASSES = 16
    }
}
