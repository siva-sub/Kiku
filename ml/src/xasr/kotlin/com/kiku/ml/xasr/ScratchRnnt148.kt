package com.kiku.ml.xasr

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.LongBuffer
import java.security.MessageDigest

/** Greedy additive RNN-T. A frame uses only its acoustic logits and the two emitted IDs. */
internal class ScratchGreedy148(
    private val vocab: Int,
    private val cap: Int = 4,
    private val predict: (older: Int, newer: Int) -> FloatArray,
) {
    init { require(vocab in 2..16_384 && cap in 1..8) }
    private var older = vocab
    private var newer = vocab
    private var cached: FloatArray? = null

    data class Frame(val ids: IntArray, val reachedCap: Boolean, val nextWouldEmit: Boolean)

    fun reset() {
        older = vocab
        newer = vocab
        cached = null
    }

    fun step(row: FloatArray, offset: Int): Frame {
        require(offset >= 0 && offset <= row.size - vocab)
        val ids = IntArray(cap)
        var count = 0
        fun winner(): Int {
            val context = cached ?: predict(older, newer).also {
                check(it.size == vocab && it.all(Float::isFinite)) { "Invalid predictor result" }
                cached = it
            }
            var best = 0
            var value = row[offset] + context[0]
            check(value.isFinite()) { "Nonfinite joiner logit" }
            for (i in 1 until vocab) {
                val x = row[offset + i] + context[i]
                check(x.isFinite()) { "Nonfinite joiner logit" }
                if (x > value) { best = i; value = x }
            }
            return best
        }
        while (count < cap) {
            val id = winner()
            if (id == 0) return Frame(ids.copyOf(count), false, false)
            ids[count++] = id
            older = newer
            newer = id
            cached = null
        }
        return Frame(ids, true, winner() != 0) // Observe the next choice without committing its token or changing history.
    }
}

/** CPU ORT feature-input diagnostic only; no microphone routing, model admission, or word time claims. */
internal class ScratchRnnt148 private constructor(
    private val acoustic: ScratchAcousticStep142,
    private val predictor: OrtSession,
    private val greedy: ScratchGreedy148,
    private val staged: MutableList<ScratchGreedy148.Frame>,
) : AutoCloseable {
    private var failed = false
    private var closed = false

    @Synchronized fun push(features: FloatArray): List<ScratchGreedy148.Frame> = collect { acoustic.push(features) }
    @Synchronized fun finish(): List<ScratchGreedy148.Frame> = collect { acoustic.finish() }
    @Synchronized fun reset() {
        check(!closed)
        acoustic.reset()
        greedy.reset()
        failed = false
    }

    private inline fun collect(run: () -> Unit): List<ScratchGreedy148.Frame> {
        check(!failed && !closed) { "Reset after failed push or open a new graph pair" }
        try {
            run()
            return staged.toList()
        } catch (problem: Exception) {
            failed = true
            throw problem
        } finally {
            staged.clear()
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        try { acoustic.close() } finally { predictor.close() }
    }

    data class GraphPin(val file: File, val bytes: Long, val sha256: String)

    companion object {
        // Digest pair attested to the same r146 portable.pt in the offline verification receipt.
        private const val ACOUSTIC = "b90ab911553aaa116eaeeb04708a4020111ab8b1ff6528251304f254211dd7de"
        private const val PREDICTOR = "a3eb718748c17783afece4e7fd8871ca42738d9f6fd2cbd9671cb9d319f3bcbd"
        const val VOCAB = 1894

        fun open(acoustic: GraphPin, predictor: GraphPin): ScratchRnnt148 {
            require(acoustic.sha256 == ACOUSTIC && acoustic.bytes == 49_922_882L) { "Wrong acoustic sibling for the pinned portable checkpoint" }
            require(predictor.sha256 == PREDICTOR && predictor.bytes == 6_879_015L) { "Wrong predictor sibling for the pinned portable checkpoint" }
            val model = predictor.file.inputStream().use { it.readNBytes(predictor.bytes.toInt() + 1) }
            check(model.size.toLong() == predictor.bytes && MessageDigest.getInstance("SHA-256").digest(model)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } == predictor.sha256) { "Wrong predictor artifact bytes" }
            val env = OrtEnvironment.getEnvironment()
            check(env.version == "1.31.1")
            val p = OrtSession.SessionOptions().use { o ->
                o.setIntraOpNumThreads(1)
                o.setInterOpNumThreads(1)
                o.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                env.createSession(model, o)
            }
            try {
                val inp = p.inputInfo.getValue("history").info as TensorInfo
                val out = p.outputInfo.getValue("logits").info as TensorInfo
                require(p.inputNames == setOf("history") && p.outputNames == setOf("logits") &&
                    inp.type == OnnxJavaType.INT64 && inp.shape.contentEquals(longArrayOf(1, 2)) &&
                    out.type == OnnxJavaType.FLOAT && out.shape.contentEquals(longArrayOf(1, VOCAB.toLong()))) { "Wrong predictor signature" }
                val decoder = ScratchGreedy148(VOCAB) { a, b ->
                    OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(a.toLong(), b.toLong())), longArrayOf(1, 2)).use { t ->
                        p.run(mapOf("history" to t)).use { result ->
                            val buf = (result.get("logits").orElseThrow() as OnnxTensor).floatBuffer
                            checkNotNull(buf)
                            check(buf.remaining() == VOCAB)
                            FloatArray(VOCAB).also { buf.get(it) }
                        }
                    }
                }
                val frames = ArrayList<ScratchGreedy148.Frame>()
                val enc = ScratchAcousticStep142.open(acoustic.file, acoustic.bytes, acoustic.sha256, VOCAB,
                    decodeLogits = { row, offset -> frames.add(decoder.step(row, offset)) })
                return ScratchRnnt148(enc, p, decoder, frames)
            } catch (problem: Exception) {
                p.close()
                throw problem
            }
        }
    }
}
