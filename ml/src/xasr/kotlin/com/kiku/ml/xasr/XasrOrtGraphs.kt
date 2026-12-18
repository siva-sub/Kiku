package com.kiku.ml.xasr

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Locale

/** Opt-in CPU backend for the fixed B1 r56 diagnostic ABI; not a sherpa model adapter. */
internal class XasrOrtGraphs private constructor(
    private val env: OrtEnvironment,
    private val encoder: OrtSession,
    private val predictor: OrtSession,
    private val joiner: OrtSession,
    override val stateShapes: List<List<Int>>,
) : XasrGraphs, AutoCloseable {
    private var closed = false
    private val caches = stateShapes.mapIndexed { i, shape ->
        val ordinal = String.format(Locale.ROOT, "%03d", i)
        Cache("state_$ordinal", "next_state_$ordinal", shape.map(Int::toLong).toLongArray())
    }

    private data class Cache(val input: String, val output: String, val shape: LongArray)

    private fun interface Inputs {
        fun add(name: String, tensor: OnnxTensor)
    }

    private fun <T> OrtSession.read(inputs: Inputs.() -> Unit, read: (OrtSession.Result) -> T): T {
        check(!closed) { "The X-ASR graph owner has been closed" }
        // Insertion order is fixed for auditability; binding and output access are name-based.
        val feeds = linkedMapOf<String, OnnxTensor>()
        try {
            Inputs { key, tensor -> feeds[key] = tensor }.inputs()
            return run(feeds).use(read)
        } finally {
            feeds.values.toList().asReversed().forEach(OnnxTensor::close)
        }
    }

    private fun floats(value: FloatArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(value), shape)

    private fun ints(value: Int): OnnxTensor =
        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(value)), longArrayOf(1))

    private fun OrtSession.Result.tensor(name: String): OnnxTensor =
        checkNotNull(get(name).orElse(null) as? OnnxTensor) { "Missing tensor result $name" }

    private fun OrtSession.Result.floats(name: String): FloatArray {
        val buf = checkNotNull(tensor(name).floatBuffer) { "Nonfloat result $name" }
        return FloatArray(buf.remaining()).also { buf.get(it) }
    }

    @Synchronized
    override fun encode(fbanks: FloatArray, processed: Int, valid: Int, states: List<FloatArray>): XasrEncoded {
        require(fbanks.size == 45 * 80 && processed >= 0 && processed % 16 == 0 && valid in 1..16)
        require(caches.size == states.size && caches.indices.all { i ->
            states[i].size.toLong() == caches[i].shape.fold(1L) { n, d -> n * d }
        }) { "Invalid X-ASR input caches" }
        return encoder.read({
            add("fbanks", floats(fbanks, longArrayOf(1, 45, 80)))
            add("processed", ints(processed))
            add("valid", ints(valid))
            caches.forEachIndexed { i, cache -> add(cache.input, floats(states[i], cache.shape)) }
        }) { result ->
            val encoded = result.floats("encoder_out")
            val length = checkNotNull(result.tensor("encoder_valid").intBuffer)
            check(encoded.size == 8 * 512 && length.remaining() == 1) { "Invalid encoder outputs" }
            XasrEncoded(
                Array(8) { i -> encoded.copyOfRange(i * 512, (i + 1) * 512) },
                length.get(),
                caches.map { result.floats(it.output) },
            )
        }
    }

    @Synchronized
    override fun predict(history: LongArray): FloatArray {
        require(history.size == 2 && history[0] in -1L..11999L && history[1] in 0L..11999L)
        return predictor.read({
            add("history", OnnxTensor.createTensor(env, LongBuffer.wrap(history), longArrayOf(1, 2)))
        }) { it.floats("decoder_out") }
    }

    @Synchronized
    override fun join(encoder: FloatArray, predictor: FloatArray): FloatArray {
        require(encoder.size == 512 && predictor.size == 512)
        return joiner.read({
            add("encoder_frame", floats(encoder, longArrayOf(1, 512)))
            add("decoder_out", floats(predictor, longArrayOf(1, 512)))
        }) { it.floats("logits") }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        var error: Throwable? = null
        for (session in listOf(joiner, predictor, encoder)) {
            try {
                session.close()
            } catch (e: Throwable) {
                if (error == null) error = e else error.addSuppressed(e)
            }
        }
        error?.let { throw it }
    }

    companion object {
        private data class Tensor(val type: OnnxJavaType, val shape: List<Long>)

        private fun tensor(type: OnnxJavaType, vararg dims: Long) = Tensor(type, dims.toList())

        private fun verifyBoundary(got: Map<String, NodeInfo>, expected: Map<String, Tensor>) {
            require(got.keys == expected.keys) { "Changed X-ASR graph boundary names" }
            for ((name, spec) in expected) {
                val info = got.getValue(name).info as? TensorInfo
                require(info?.type == spec.type && info.shape.toList() == spec.shape) { "Changed X-ASR tensor $name" }
            }
        }

        private fun validate(backend: XasrOrtGraphs, checkpoint: String) {
            val f = OnnxJavaType.FLOAT
            val int = OnnxJavaType.INT32
            val cacheIns = backend.caches.associate { it.input to Tensor(f, it.shape.toList()) }
            val cacheOuts = backend.caches.associate { it.output to Tensor(f, it.shape.toList()) }
            val projected = tensor(f, 1, 512)
            with(backend) {
                for (net in listOf(encoder, predictor, joiner)) {
                    val meta = net.metadata.customMetadata
                    require(meta["checkpoint_sha256"] == checkpoint && meta["blank_id"] == "0" &&
                        meta["vocab_size"] == "12000" &&
                        meta["diagnostic_contract"] == "fixed-B1 custom stateful step; not a sherpa-onnx package") {
                        "Changed X-ASR graph metadata"
                    }
                }
                verifyBoundary(encoder.inputInfo, mapOf("fbanks" to tensor(f, 1, 45, 80),
                    "processed" to tensor(int, 1), "valid" to tensor(int, 1)) + cacheIns)
                verifyBoundary(encoder.outputInfo, mapOf("encoder_out" to tensor(f, 1, 8, 512),
                    "encoder_valid" to tensor(int, 1)) + cacheOuts)
                verifyBoundary(predictor.inputInfo, mapOf("history" to tensor(OnnxJavaType.INT64, 1, 2)))
                verifyBoundary(predictor.outputInfo, mapOf("decoder_out" to projected))
                verifyBoundary(joiner.inputInfo, mapOf("encoder_frame" to projected, "decoder_out" to projected))
                verifyBoundary(joiner.outputInfo, mapOf("logits" to tensor(f, 1, 12000)))
            }
        }

        fun open(bundle: XasrBundle, threads: Int = 2): XasrOrtGraphs {
            require(threads in 1..8)
            val env = OrtEnvironment.getEnvironment()
            val opened = mutableListOf<OrtSession>()
            try {
                return OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(threads)
                    options.setInterOpNumThreads(1)
                    options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                    options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
                    options.addCPU(true)
                    for (file in listOf(bundle.encoder, bundle.decoder, bundle.joiner)) {
                        opened.add(env.createSession(file.absolutePath, options))
                    }
                    XasrOrtGraphs(env, opened[0], opened[1], opened[2], bundle.stateShapes).also {
                        validate(it, bundle.checkpointSha256)
                    }
                }
            } catch (e: Throwable) {
                for (session in opened.asReversed()) {
                    try { session.close() } catch (closing: Throwable) { e.addSuppressed(closing) }
                }
                throw e
            }
        }
    }
}
