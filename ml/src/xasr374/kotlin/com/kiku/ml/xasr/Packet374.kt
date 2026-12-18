package com.kiku.ml.xasr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest

/** One shared CPU session. Each line owns its entire acoustic history, including the four deferred frames. */
internal class Packet374 private constructor(private val env: OrtEnvironment, private val session: OrtSession) : AutoCloseable {
    /** Per-voice acoustic state. The first invocation has no pending speech to revise. */
    class Cache {
        val conv = FloatArray(16 * 4 * 768)
        val key = FloatArray(2 * 64 * 64)
        val value = FloatArray(key.size)
        val valid = arrayOf(BooleanArray(64))
        val pending = FloatArray(4 * 768)

        /** Clear at cancellation or a real endpoint, never at a packet or language boundary. */
        fun clear() {
            conv.fill(0f)
            key.fill(0f)
            value.fill(0f)
            valid[0].fill(false)
            pending.fill(0f)
        }
    }

    /** Output rows 0–3 repair the old tail; 4–11 are the new immediate reading. */
    fun infer(cache: Cache, frames: FloatArray, length: Int, scores: FloatArray) {
        require(length in 1..32 && frames.size == 32 * 80 && scores.size == 12 * 12000)
        frames.fill(-23.02585093f, length * 80)
        val inputs = linkedMapOf<String, OnnxTensor>()
        fun input(name: String, data: FloatArray, vararg shape: Long) {
            inputs[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
        }
        try {
            input("frames", frames, 1, 32, 80)
            val size = LongBuffer.wrap(longArrayOf(length.toLong()))
            inputs["length"] = OnnxTensor.createTensor(env, size, longArrayOf(1))
            input("conv", cache.conv, 16, 1, 4, 768)
            input("key", cache.key, 1, 2, 64, 64)
            input("value", cache.value, 1, 2, 64, 64)
            inputs["valid"] = OnnxTensor.createTensor(env, cache.valid)
            input("pending", cache.pending, 1, 4, 768)
            session.run(inputs).use { result ->
                fun tensor(name: String, vararg shape: Long): OnnxTensor {
                    val t = result.get(name).orElse(null) as? OnnxTensor ?: error("Missing $name")
                    check(t.info.shape.contentEquals(shape))
                    return t
                }
                check(tensor("count", 1).longBuffer.get(0) == (length + 3L) / 4)
                tensor("scores", 1, 12, 12000).floatBuffer.get(scores)
                if (length == 32) {
                    tensor("next_conv", 16, 1, 4, 768).floatBuffer.get(cache.conv)
                    tensor("next_key", 1, 2, 64, 64).floatBuffer.get(cache.key)
                    tensor("next_value", 1, 2, 64, 64).floatBuffer.get(cache.value)
                    tensor("next_pending", 1, 4, 768).floatBuffer.get(cache.pending)
                    val mask = tensor("next_valid", 1, 64).value as Array<*>
                    (mask.single() as BooleanArray).copyInto(cache.valid[0])
                }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    override fun close() = session.close()

    companion object {
        private const val LENGTH = 157_521_648
        private const val HASH = "fd504f4149cf735163c1146ae3355d2f03748e52d64399022f2648bff7c57278"

        /** Load only the verified Old/Late encoder and joint head. No downloaded or bundled assets. */
        fun open(graph: File): Packet374 {
            require(graph.isFile && graph.length() == LENGTH.toLong())
            val model = ByteBuffer.allocateDirect(LENGTH)
            graph.inputStream().channel.use { input ->
                while (model.hasRemaining()) check(input.read(model) > 0)
            }
            model.rewind()
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(model.asReadOnlyBuffer())
            require(digest.digest().joinToString("") { "%02x".format(it) } == HASH)
            val env = OrtEnvironment.getEnvironment()
            check(env.version == "1.31.1")
            val session = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                opts.setInterOpNumThreads(1)
                opts.addConfigEntry("session.intra_op.allow_spinning", "0")
                env.createSession(model, opts)
            }
            return Packet374(env, session)
        }
    }
}
