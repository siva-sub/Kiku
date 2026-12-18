package com.kiku.ml.xasr

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest

/** Opt-in, CPU-only feature diagnostic. Not a microphone frontend, ASR slot, or release model. */
internal class ScratchAcousticStep142 private constructor(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
    val vocabularySize: Int,
    private val observeRawFrame: ((id: Int, topTwoMargin: Float) -> Unit)?,
    private val decodeLogits: ((FloatArray, Int) -> Unit)?,
) : AutoCloseable {
    private var closed = false
    private var carries = shapes.drop(1).map { FloatArray(it.elements()) }
    private val buffered = FloatArray(FEATURES * CHUNK)
    private var bufferedFrames = 0
    private var finished = false
    private var prev = 0

    init {
        validate(session.inputInfo, inputs.zip(shapes))
        validate(session.outputInfo, outputs.zip(listOf(longArrayOf(1, 3, vocabularySize.toLong())) + shapes.drop(1)))
    }

    /** Accept only complete 80-bin frames. Empty input is a no-op. Output contains new collapsed IDs. */
    @Synchronized
    fun push(features: FloatArray): IntArray {
        require(features.size % FEATURES == 0 && features.all(Float::isFinite)) { "Invalid finite whole feature frames" }
        check(!closed && !finished) { "Reset or reopen before restarting the stream" }
        val ids = ArrayList<Int>()
        var offset = 0
        while (offset < features.size) {
            val frames = minOf(CHUNK - bufferedFrames, (features.size - offset) / FEATURES)
            features.copyInto(buffered, bufferedFrames * FEATURES, offset, offset + frames * FEATURES)
            bufferedFrames += frames
            offset += frames * FEATURES
            if (bufferedFrames == CHUNK) {
                infer(CHUNK, true, ids)
                bufferedFrames = 0
            }
        }
        return ids.toIntArray()
    }

    /** Final valid frames are sliced from the padded call. All state from that call is discarded. */
    @Synchronized
    fun finish(): IntArray {
        check(!closed) { "Closed acoustic diagnostic" }
        if (finished) return intArrayOf()
        val result = ArrayList<Int>()
        if (bufferedFrames > 0) {
            buffered.fill(0f, bufferedFrames * FEATURES)
            infer(bufferedFrames, false, result)
        }
        finished = true
        bufferedFrames = 0
        return result.toIntArray()
    }

    @Synchronized
    fun reset() {
        check(!closed) { "Closed acoustic diagnostic" }
        carries.forEach { it.fill(0f) }
        buffered.fill(0f)
        bufferedFrames = 0
        finished = false
        prev = 0
    }

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            carries = emptyList()
            session.close()
        }
    }

    private fun infer(valid: Int, retain: Boolean, ids: MutableList<Int>) {
        val tensors = linkedMapOf<String, OnnxTensor>()
        try {
            (listOf(buffered) + carries).forEachIndexed { i, value ->
                tensors[inputs[i]] = OnnxTensor.createTensor(environment, FloatBuffer.wrap(value), shapes[i])
            }
            session.run(tensors).use { result ->
                val out = result.floats("logits", 3 * vocabularySize)
                val carry = if (retain) outputs.drop(1).mapIndexed { i, name ->
                    result.floats(name, shapes[i + 1].elements())
                } else null
                // First-on-tie matches torch.argmax. Blanks reset CTC repeat suppression.
                for (i in 0 until (valid + 3) / 4) {
                    val start = i * vocabularySize
                    decodeLogits?.invoke(out, start)
                    if (decodeLogits != null && observeRawFrame == null) continue
                    var winner = 0
                    for (t in 1 until vocabularySize) if (out[start + t] > out[start + winner]) winner = t
                    if (observeRawFrame != null) {
                        var runnerUp = Float.NEGATIVE_INFINITY
                        for (t in 0 until vocabularySize) if (t != winner) runnerUp = maxOf(runnerUp, out[start + t])
                        observeRawFrame.invoke(winner, out[start + winner] - runnerUp)
                    }
                    if (winner != 0 && winner != prev) ids.add(winner)
                    prev = winner
                }
                if (carry != null) carries = carry
            }
        } finally {
            tensors.values.toList().asReversed().forEach(OnnxTensor::close)
        }
    }

    private fun OrtSession.Result.floats(name: String, count: Int): FloatArray {
        val tensor = get(name).orElse(null) as? OnnxTensor ?: error("Missing acoustic output $name")
        val buffer = tensor.floatBuffer ?: error("Wrong acoustic output type $name")
        check(buffer.remaining() == count) { "Wrong acoustic output extent $name" }
        return FloatArray(count).also { out ->
            buffer.get(out)
            check(out.all(Float::isFinite)) { "Nonfinite acoustic output $name" }
        }
    }

    companion object {
        private const val CHUNK = 12
        private const val FEATURES = 80
        private const val VERSION = "1.31.1"
        private val inputs = listOf("features", "conv1_tail", "conv2_tail") + (0..4).flatMap { listOf("h$it", "c$it") }
        private val outputs = listOf("logits") + inputs.drop(1).map { "next_$it" }
        private val shapes = listOf(longArrayOf(1, 12, 80), longArrayOf(1, 4, 80), longArrayOf(1, 2, 512)) +
            List(10) { longArrayOf(1, 1, 512) }

        /** The optional decoder consumes each real frame inline; values must not be mutated or retained. */
        fun open(file: File, bytes: Long, sha256: String, vocab: Int,
                 observeRawFrame: ((id: Int, topTwoMargin: Float) -> Unit)? = null,
                 decodeLogits: ((FloatArray, Int) -> Unit)? = null): ScratchAcousticStep142 {
            require(bytes in 1..100_000_000 && vocab in 2..16_384 && sha256.matches(Regex("[0-9a-f]{64}")))
            require(file.isFile && file.length() == bytes)
            val graph = file.inputStream().use { it.readNBytes(bytes.toInt() + 1) }
            check(graph.size.toLong() == bytes && MessageDigest.getInstance("SHA-256").digest(graph)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } == sha256) { "Wrong pinned diagnostic ONNX bytes" }
            val env = OrtEnvironment.getEnvironment()
            check(env.version == VERSION) { "Native ONNX Runtime mismatch" }
            val session = OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                options.setInterOpNumThreads(1)
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                env.createSession(graph, options)
            }
            return try { ScratchAcousticStep142(env, session, vocab, observeRawFrame, decodeLogits) } catch (failure: Exception) {
                session.close()
                throw failure
            }
        }

        private fun validate(advertised: Map<String, NodeInfo>, expected: List<Pair<String, LongArray>>) {
            require(advertised.keys == expected.map { it.first }.toSet()) { "Wrong diagnostic I/O names" }
            for ((name, shape) in expected) {
                val info = advertised.getValue(name).info as? TensorInfo ?: error("Non-tensor diagnostic I/O $name")
                require(info.type == OnnxJavaType.FLOAT && info.shape.contentEquals(shape)) { "Wrong diagnostic dtype or shape $name" }
            }
        }

        private fun LongArray.elements(): Int = fold(1L, Long::times).toInt()
    }
}
