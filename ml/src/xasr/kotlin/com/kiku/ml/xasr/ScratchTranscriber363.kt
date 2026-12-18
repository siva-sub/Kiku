package com.kiku.ml.xasr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest

/**
 * Opt-in scratch PCM → live text adapter. Same private graph and historical EOF as ScratchGqa299,
 * but read all acoustic scores before any argmax collapse. One serial owner per speaker. Keep a
 * single open line for this stream and replace it with each preview; only persist [finish].
 */
internal class ScratchTranscriber363 private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val pieces: ScratchPieces363,
    private val counts: ByteArray?,
) : AutoCloseable {
    private val bank = ScratchFbank143()
    private val packet = FloatArray(32 * 80)
    private val conv = FloatArray(16 * 4 * 768)
    private val key = FloatArray(2 * 64 * 64)
    private val value = FloatArray(key.size)
    private val valid = arrayOf(BooleanArray(64))
    private var beam: ScratchBeam363? = null
    private var pending = 0
    private var samples = 0
    private var closed = false

    /** Start a genuinely new utterance, never one per microphone callback or hesitation. */
    fun start() {
        check(!closed && beam == null)
        beam = ScratchBeam363(pieces, counts)
    }

    /** Finite mono 16 kHz input. Short callbacks buffer without producing a false empty preview. */
    fun push(pcm: FloatArray): List<Preview363> {
        val decoder = checkNotNull(beam)
        val end = samples.toLong() + pcm.size
        require(((end + 80) / 160 + 69) / 4 <= 4096) { "Input exceeds the bounded scratch utterance" }
        require(pcm.all(Float::isFinite))
        val updates = mutableListOf<Preview363>()
        var pos = 0
        try {
            while (pos < pcm.size) {
                val next = minOf(pcm.size, pos + 4096)
                accept(bank.push(pcm.copyOfRange(pos, next))) { updates.add(decoder.push(it)) }
                pos = next
            }
            samples = end.toInt()
        } catch (failure: Throwable) {
            discard()
            throw failure
        }
        return updates
    }

    /** At true EOF only: expose a single final revision, not intermediate guesses made during padding. */
    fun finish(): Preview363 {
        val decoder = checkNotNull(beam)
        try {
            if (samples == 0) return decoder.finish()
            val frames = ((samples + 80) / 160 + 69) / 4
            val live = maxOf(0, (samples - 120) / 5120) * 8
            val tail = FloatArray((frames - live) * VOCAB)
            var cursor = 0
            fun collect(scores: FloatArray) {
                scores.copyInto(tail, cursor)
                cursor += scores.size
            }
            accept(bank.push(FloatArray(10560)), ::collect)
            accept(bank.finish(), ::collect)
            if (pending > 0) collect(infer())
            check(cursor == tail.size)
            return decoder.finish(tail)
        } finally {
            discard()
        }
    }

    /** Cancel without inventing an endpoint or carrying any decoder state into the next utterance. */
    fun discard() {
        beam?.close()
        beam = null
        bank.reset()
        packet.fill(0f)
        conv.fill(0f)
        key.fill(0f)
        value.fill(0f)
        valid[0].fill(false)
        pending = 0
        samples = 0
    }

    override fun close() {
        if (closed) return
        closed = true
        discard()
        session.close()
    }

    private inline fun accept(rows: Array<FloatArray>, emit: (FloatArray) -> Unit) {
        for (row in rows) {
            check(row.size == 80 && row.all(Float::isFinite))
            row.copyInto(packet, pending * 80)
            pending++
            if (pending == 32) emit(infer())
        }
    }

    private fun infer(): FloatArray {
        check(pending in 1..32)
        packet.fill(-23.02585093f, pending * 80)
        val inputs = linkedMapOf<String, OnnxTensor>()
        fun add(name: String, data: FloatArray, vararg shape: Long) {
            inputs[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
        }
        try {
            add("frames", packet, 1, 32, 80)
            val length = LongBuffer.wrap(longArrayOf(pending.toLong()))
            inputs["length"] = OnnxTensor.createTensor(env, length, longArrayOf(1))
            add("conv", conv, 16, 1, 4, 768)
            add("key", key, 1, 2, 64, 64)
            add("value", value, 1, 2, 64, 64)
            inputs["valid"] = OnnxTensor.createTensor(env, valid)
            session.run(inputs).use { result ->
                fun tensor(name: String, vararg shape: Long): OnnxTensor {
                    val t = result.get(name).orElse(null) as? OnnxTensor ?: error("Missing $name")
                    check(t.info.shape.contentEquals(shape))
                    return t
                }
                val count = (pending + 3) / 4
                check(tensor("count", 1).longBuffer.get(0) == count.toLong())
                val scores = FloatArray(count * VOCAB)
                tensor("logits", 1, 8, VOCAB.toLong()).floatBuffer.get(scores)
                if (pending == 32) {
                    tensor("next_conv", 16, 1, 4, 768).floatBuffer.get(conv)
                    tensor("next_key", 1, 2, 64, 64).floatBuffer.get(key)
                    tensor("next_value", 1, 2, 64, 64).floatBuffer.get(value)
                    val mask = tensor("next_valid", 1, 64).value as Array<*>
                    (mask.single() as BooleanArray).copyInto(valid[0])
                }
                pending = 0
                return scores
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    companion object {
        private const val VOCAB = 12000

        /** Only load the pinned scratch export; the optional training-only count prior is verified at start. */
        fun open(graph: File, table: ByteArray, prior: ByteArray?): ScratchTranscriber363 {
            require(graph.isFile && graph.length() == 155_148_600L)
            val pieces = ScratchPieces363(table)
            val counts = prior?.copyOf()
            val model = ByteBuffer.allocateDirect(155_148_600)
            graph.inputStream().channel.use { input ->
                while (model.hasRemaining()) check(input.read(model) > 0)
            }
            model.rewind()
            val hash = MessageDigest.getInstance("SHA-256")
            hash.update(model.asReadOnlyBuffer())
            check(hash.digest().joinToString("") { "%02x".format(it) } == ScratchGqa299.SHA256)
            val env = OrtEnvironment.getEnvironment()
            check(env.version == "1.31.1")
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                env.createSession(model, options)
            }
            return ScratchTranscriber363(env, session, pieces, counts)
        }
    }
}
