package com.kiku.ml.xasr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest

/** One diagnostic stream, one owner. No catalogue entry, endpoint detector or app routing. */
internal class ScratchGqa299 private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val ending: Ending,
) : AutoCloseable {
    enum class Ending { HISTORICAL, GUARD }

    // Fixed-state causal convolution and 64 previous stacks of grouped attention.
    private val bank = ScratchFbank143()
    private val packet = FloatArray(32 * 80)
    private val conv = FloatArray(16 * 4 * 768)
    private val key = FloatArray(2 * 64 * 64)
    private val value = FloatArray(key.size)
    private val valid = arrayOf(BooleanArray(64))
    private var pending = 0
    private var samples = 0L
    private var previous = 0
    private var finished = false
    private var closed = false

    var packets = 0L
        private set
    var stacks = 0L
        private set

    /** Test-only observers, invoked inline. Feature rows are not retained by this stream. */
    internal var onFrame: ((FloatArray) -> Unit)? = null
    internal var onDecision: ((Int) -> Unit)? = null

    fun push(pcm: FloatArray): IntArray {
        check(!closed && !finished)
        require(pcm.all(Float::isFinite))
        val ids = ArrayList<Int>()
        var pos = 0
        while (pos < pcm.size) {
            val count = minOf(pcm.size - pos, 4096)
            accept(bank.push(pcm.copyOfRange(pos, pos + count)), ids)
            samples += count
            pos += count
        }
        return ids.toIntArray()
    }

    /** Only at actual stream EOF. Never introduce a new EOF at a microphone or VAD callback. */
    fun finish(): IntArray {
        check(!closed)
        if (finished) return intArrayOf()
        finished = true
        if (samples == 0L) return intArrayOf()
        val ids = ArrayList<Int>()
        val n = (samples + 80) / 160
        val target = when (ending) {
            Ending.HISTORICAL -> n + 66
            Ending.GUARD -> ((n + 31) / 32 + 1) * 32
        }
        val zeros = when (ending) {
            Ending.HISTORICAL -> 10560
            Ending.GUARD -> (target * 160 + 120 - samples).toInt()
        }
        check(zeros in 1..10560)
        accept(bank.push(FloatArray(zeros)), ids)
        // The guard endpoint takes only right-complete frames. Do not create another reflected row.
        if (ending == Ending.HISTORICAL) accept(bank.finish(), ids) else bank.reset()
        check(packets * 32 + pending == target)
        if (pending != 0) infer(ids)
        check(stacks == (target + 3) / 4)
        return ids.toIntArray()
    }

    fun reset() {
        check(!closed)
        bank.reset()
        packet.fill(0f)
        conv.fill(0f)
        key.fill(0f)
        value.fill(0f)
        valid[0].fill(false)
        samples = 0
        pending = 0
        previous = 0
        packets = 0
        stacks = 0
        finished = false
    }

    override fun close() {
        if (closed) return
        reset()
        onDecision = null
        onFrame = null
        closed = true
        session.close()
    }

    private fun accept(rows: Array<FloatArray>, ids: MutableList<Int>) {
        for (row in rows) {
            check(row.size == 80 && row.all(Float::isFinite))
            row.copyInto(packet, pending * 80)
            onFrame?.invoke(row)
            pending++
            if (pending == 32) infer(ids)
        }
    }

    private fun infer(ids: MutableList<Int>) {
        check(pending == 32 || (finished && pending in 1..31))
        packet.fill(-23.02585093f, pending * 80)
        val inputs = linkedMapOf<String, OnnxTensor>()
        fun add(name: String, floats: FloatArray, vararg shape: Long) {
            inputs[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), shape)
        }
        try {
            add("frames", packet, 1, 32, 80)
            inputs["length"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(pending.toLong())), longArrayOf(1))
            add("conv", conv, 16, 1, 4, 768)
            add("key", key, 1, 2, 64, 64)
            add("value", value, 1, 2, 64, 64)
            inputs["valid"] = OnnxTensor.createTensor(env, valid)
            session.run(inputs).use { out ->
                fun tensor(name: String, vararg shape: Long): OnnxTensor {
                    val t = out.get(name).orElse(null) as? OnnxTensor ?: error("Missing $name")
                    check(t.info.shape.contentEquals(shape)) { "Invalid $name dimensions" }
                    return t
                }
                val count = (pending + 3) / 4
                check(tensor("count", 1).longBuffer.get(0) == count.toLong())
                val logits = tensor("logits", 1, 8, 12000).floatBuffer
                if (pending == 32) {
                    tensor("next_conv", 16, 1, 4, 768).floatBuffer.get(conv)
                    tensor("next_key", 1, 2, 64, 64).floatBuffer.get(key)
                    tensor("next_value", 1, 2, 64, 64).floatBuffer.get(value)
                    val mask = tensor("next_valid", 1, 64).value as Array<*>
                    (mask.single() as BooleanArray).copyInto(valid[0])
                    check(valid[0].count { it } == minOf(64L, stacks + 8).toInt())
                }
                repeat(count) {
                    var best = Float.NEGATIVE_INFINITY
                    var symbol = 0
                    for (i in 0 until 12000) {
                        val logit = logits.get()
                        check(logit.isFinite())
                        if (logit > best) {
                            symbol = i
                            best = logit
                        }
                    }
                    onDecision?.invoke(symbol)
                    if (symbol != 0 && symbol != previous) ids.add(symbol)
                    previous = symbol
                }
                stacks += count
                packets++
                pending = 0
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    companion object {
        const val SHA256 = "5e6158bda4e442e1c53790d3eb24cc310d08000f56f0a998cf8b35f54f920f47"

        /** Only the authenticated private r276 clean mean packet export, never an arbitrary model. */
        fun open(graph: File, ending: Ending): ScratchGqa299 {
            require(graph.isFile && graph.length() == 155_148_600L)
            // Verify and load the same bytes, without a second path lookup or a 155 MB Java array.
            val model = ByteBuffer.allocateDirect(155_148_600)
            graph.inputStream().buffered().use { input ->
                val buf = ByteArray(65_536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    model.put(buf, 0, n)
                }
            }
            check(!model.hasRemaining())
            model.rewind()
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(model.asReadOnlyBuffer())
            check(digest.digest().joinToString("") { "%02x".format(it) } == SHA256)
            val env = OrtEnvironment.getEnvironment()
            check(env.version == "1.31.1")
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                env.createSession(model, options)
            }
            return ScratchGqa299(env, session, ending)
        }
    }
}
