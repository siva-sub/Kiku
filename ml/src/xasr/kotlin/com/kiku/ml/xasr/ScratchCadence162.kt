package com.kiku.ml.xasr

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.DataInputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest

/** Static stride-two ABI shared by the two cadence graphs. Both chunks start on phase zero. */
internal class ScratchCadenceShape162(val chunk: Int, val vocab: Int) {
    init {
        require(chunk == 4 || chunk == 12) { "Expected cadence chunk of 4 or 12 feature frames" }
        require(vocab in 2..16_384)
    }

    val features = Tensor("features", longArrayOf(1, chunk.toLong(), BINS.toLong()))
    val logits = Tensor("logits", longArrayOf(1, validRows(chunk).toLong(), vocab.toLong()))
    val carries = listOf(Tensor("conv1_tail", longArrayOf(1, 4, 80)), Tensor("conv2_tail", longArrayOf(1, 2, 512))) +
        (0..4).flatMap { layer -> listOf(Tensor("h$layer", longArrayOf(1, 1, 512)), Tensor("c$layer", longArrayOf(1, 1, 512))) }
    val acousticInputs = listOf(features) + carries
    val carryOutputs = carries.map { Tensor("next_${it.name}", it.dimensions) }
    val acousticOutputs = listOf(logits) + carryOutputs
    val predictorInput = Tensor("history", longArrayOf(1, 2), OnnxJavaType.INT64)
    val predictorOutput = Tensor("logits", longArrayOf(1, vocab.toLong()))

    /** Only anchors at feature indices 0, 2, … below the real extent are observable. */
    fun validRows(realFrames: Int): Int {
        require(realFrames in 0..chunk)
        return (realFrames + 1) / 2
    }

    fun zeroCarries(): List<FloatArray> = carries.map { FloatArray(it.elements) }

    class Tensor(val name: String, val dimensions: LongArray, val type: OnnxJavaType = OnnxJavaType.FLOAT) {
        val elements: Int = dimensions.fold(1L, Long::times).toInt()
    }

    companion object {
        const val BINS = 80
    }
}

/** Feature-only diagnostic; runs synchronously on the caller thread with sequential, single-thread CPU ORT. */
internal class ScratchCadence162 internal constructor(
    private val shape: ScratchCadenceShape162,
    private val acoustic: Acoustic,
    private val greedy: ScratchGreedy148,
    private val release: () -> Unit,
) : AutoCloseable {
    private val buffered = FloatArray(shape.features.elements)
    private var used = 0
    private var carries = shape.zeroCarries()
    private var finished = false
    private var failed = false
    private var closed = false

    /** The backend reads the window and carries synchronously, without retaining or mutating them. */
    internal fun interface Acoustic {
        fun run(window: FloatArray, carries: List<FloatArray>, retainCarry: Boolean): AcousticResult
    }

    internal data class AcousticResult(val logits: FloatArray, val nextCarries: List<FloatArray>?)

    /** Accept complete finite 80-bin feature frames; return one record per acoustic row, including blanks. */
    @Synchronized
    fun push(features: FloatArray): List<ScratchGreedy148.Frame> {
        ensureUsable()
        check(!finished) { "Reset before starting a new cadence stream" }
        require(features.size % ScratchCadenceShape162.BINS == 0 && features.all(Float::isFinite)) {
            "Expected whole finite cadence feature frames"
        }
        if (features.isEmpty()) return emptyList()
        return collect { frames ->
            var offset = 0
            while (offset < features.size) {
                val take = minOf(buffered.size - used, features.size - offset)
                features.copyInto(buffered, used, offset, offset + take)
                used += take
                offset += take
                if (used == buffered.size) {
                    infer(shape.chunk, retain = true, frames)
                    used = 0
                }
            }
        }
    }

    /** Flush just the valid rows of a padded final call. The padded carries are never retained. */
    @Synchronized
    fun finish(): List<ScratchGreedy148.Frame> {
        ensureUsable()
        if (finished) return emptyList()
        val frames = if (used == 0) emptyList() else collect {
            buffered.fill(0f, fromIndex = used)
            infer(used / ScratchCadenceShape162.BINS, retain = false, it)
        }
        used = 0
        finished = true
        return frames
    }

    /** Start a fresh stream on the same graphs with zero acoustic state and startup predictor history. */
    @Synchronized
    fun reset() {
        check(!closed) { "Closed cadence diagnostic" }
        buffered.fill(0f)
        used = 0
        carries = shape.zeroCarries()
        greedy.reset()
        finished = false
        failed = false
    }

    /** Release both sessions without implicitly flushing. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        carries = emptyList()
        buffered.fill(0f)
        greedy.reset()
        release()
    }

    private fun ensureUsable() {
        check(!closed) { "Closed cadence diagnostic" }
        check(!failed) { "Reset after cadence inference failure" }
    }

    private inline fun collect(block: (MutableList<ScratchGreedy148.Frame>) -> Unit): List<ScratchGreedy148.Frame> =
        try {
            ArrayList<ScratchGreedy148.Frame>().also(block)
        } catch (problem: Exception) {
            failed = true
            throw problem
        }

    private fun infer(realFrames: Int, retain: Boolean, frames: MutableList<ScratchGreedy148.Frame>) {
        val result = acoustic.run(buffered, carries, retain)
        check(result.logits.isValid(shape.logits)) { "Invalid cadence acoustic logits" }
        val next = if (retain) {
            checkNotNull(result.nextCarries).also { state ->
                check(state.size == shape.carryOutputs.size && state.indices.all { state[it].isValid(shape.carryOutputs[it]) }) {
                    "Invalid cadence acoustic carries"
                }
            }
        } else null
        for (row in 0 until shape.validRows(realFrames)) {
            frames.add(greedy.step(result.logits, row * shape.vocab))
        }
        if (next != null) carries = next
    }

    companion object {
        private const val ORT_VERSION = "1.31.1"
        private const val VOCAB = 1894
        // All three files are r162 exports of the same frozen r156 stride-two checkpoint (2026-11-24).
        private val ACOUSTIC4 = Artifact(49_922_882L, "21ae16c23025336aafefae06398211422a18d7e6878390cd18e7c961e49b55e1")
        private val ACOUSTIC12 = Artifact(49_922_882L, "938f495258dcafba48d26b9b6d322eddb45543888ce1ec0f39cb5b15e14fb72a")
        private val PREDICTOR = Artifact(6_879_015L, "dc675af474eab03bb72dbd2fcb2bd2c2b8e061e261a4a3ce2eee2c2dcbd9da03")

        /** Open only the acoustic graph for this cadence and its pinned predictor sibling. */
        fun open(
            acoustic: ScratchRnnt148.GraphPin,
            predictor: ScratchRnnt148.GraphPin,
            chunk: Int,
            cap: Int = 4,
        ): ScratchCadence162 {
            val shape = ScratchCadenceShape162(chunk, VOCAB)
            require(cap in 1..8) { "Expected cadence decode cap in 1..8" }
            val acousticPin = if (chunk == 4) ACOUSTIC4 else ACOUSTIC12
            acousticPin.validate(acoustic, "acoustic chunk $chunk")
            PREDICTOR.validate(predictor, "predictor")
            val acousticBytes = acoustic.readVerified()
            val predictorBytes = predictor.readVerified()
            val env = OrtEnvironment.getEnvironment()
            check(env.version == ORT_VERSION) { "Native ONNX Runtime mismatch for cadence diagnostic" }
            return makeOrClose(env.createCpuSession(acousticBytes)) { encoder ->
                validate(encoder.inputInfo, shape.acousticInputs)
                validate(encoder.outputInfo, shape.acousticOutputs)
                makeOrClose(env.createCpuSession(predictorBytes)) { head ->
                    validate(head.inputInfo, listOf(shape.predictorInput))
                    validate(head.outputInfo, listOf(shape.predictorOutput))
                    val decoder = ScratchGreedy148(shape.vocab, cap) { older, newer ->
                        val input = shape.predictorInput
                        val history = LongBuffer.wrap(longArrayOf(older.toLong(), newer.toLong()))
                        OnnxTensor.createTensor(env, history, input.dimensions).use { tensor ->
                            head.run(mapOf(input.name to tensor)).use { it.floats(shape.predictorOutput) }
                        }
                    }
                    ScratchCadence162(shape, OrtAcoustic(env, encoder, shape), decoder) {
                        head.use { encoder.close() }
                    }
                }
            }
        }

        private class Artifact(val bytes: Long, val sha256: String) {
            fun validate(pin: ScratchRnnt148.GraphPin, role: String) {
                require(bytes > 0L && pin.bytes == bytes && pin.sha256 == sha256) { "Wrong pinned cadence $role graph" }
            }
        }

        private class OrtAcoustic(
            private val env: OrtEnvironment,
            private val session: OrtSession,
            private val shape: ScratchCadenceShape162,
        ) : Acoustic {
            override fun run(window: FloatArray, carries: List<FloatArray>, retainCarry: Boolean): AcousticResult {
                val tensors = linkedMapOf<String, OnnxTensor>()
                try {
                    for ((i, spec) in shape.acousticInputs.withIndex()) {
                        val values = if (i == 0) window else carries[i - 1]
                        tensors[spec.name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(values), spec.dimensions)
                    }
                    val outputs = if (retainCarry) session.outputNames else setOf(shape.logits.name)
                    return session.run(tensors, outputs).use { result ->
                        val next = if (retainCarry) shape.carryOutputs.map { result.floats(it) } else null
                        AcousticResult(result.floats(shape.logits), next)
                    }
                } finally {
                    tensors.values.toList().asReversed().forEach(OnnxTensor::close)
                }
            }
        }

        private fun ScratchRnnt148.GraphPin.readVerified(): ByteArray {
            require(file.isFile && file.length() == bytes) { "Wrong cadence graph file extent" }
            val graph = ByteArray(bytes.toInt())
            DataInputStream(file.inputStream()).use {
                it.readFully(graph)
                check(it.read() == -1) { "Unexpected trailing cadence graph bytes" }
            }
            check(MessageDigest.getInstance("SHA-256").digest(graph)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') } == sha256) {
                "Wrong pinned cadence graph bytes"
            }
            return graph
        }

        private fun OrtEnvironment.createCpuSession(graph: ByteArray): OrtSession = OrtSession.SessionOptions().use {
            it.setIntraOpNumThreads(1)
            it.setInterOpNumThreads(1)
            it.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            createSession(graph, it)
        }

        private inline fun <T> makeOrClose(session: OrtSession, build: (OrtSession) -> T): T = try {
            build(session)
        } catch (problem: Throwable) {
            runCatching { session.close() }.exceptionOrNull()?.let(problem::addSuppressed)
            throw problem
        }

        private fun validate(advertised: Map<String, NodeInfo>, expected: List<ScratchCadenceShape162.Tensor>) {
            require(advertised.keys == expected.map { it.name }.toSet()) { "Wrong cadence graph names" }
            for (spec in expected) {
                val info = advertised.getValue(spec.name).info as? TensorInfo ?: error("Non-tensor cadence I/O ${spec.name}")
                require(info.type == spec.type && info.shape.contentEquals(spec.dimensions)) {
                    "Wrong cadence graph dtype or shape ${spec.name}"
                }
            }
        }

        private fun OrtSession.Result.floats(spec: ScratchCadenceShape162.Tensor): FloatArray {
            val tensor = get(spec.name).orElse(null) as? OnnxTensor ?: error("Missing cadence output ${spec.name}")
            val buffer = tensor.floatBuffer ?: error("Wrong cadence output type ${spec.name}")
            check(buffer.remaining() == spec.elements) { "Wrong cadence output extent ${spec.name}" }
            return FloatArray(spec.elements).also { buffer.get(it) }
        }

        private fun FloatArray.isValid(spec: ScratchCadenceShape162.Tensor): Boolean = size == spec.elements && all(Float::isFinite)
    }
}
