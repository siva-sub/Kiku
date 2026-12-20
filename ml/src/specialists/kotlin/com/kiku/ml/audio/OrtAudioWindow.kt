package com.kiku.ml.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel.MapMode.READ_ONLY
import java.security.MessageDigest

/** Map only the uncompressed asset range; avoid a second full graph copy in the Android heap. */
internal fun openAudioWindow(graph: AudioGraph, assets: AssetManager): AudioWindow {
    val data = assets.openFd(graph.asset).use { fd ->
        check(fd.length == graph.bytes) { "Unexpected audio model size" }
        FileInputStream(fd.fileDescriptor).use { input ->
            input.channel.map(READ_ONLY, fd.startOffset, fd.length)
        }
    }
    return graph.open(data)
}

/** Hash precisely the mapped bytes that ORT will read, before creating any native session. */
internal fun AudioGraph.open(data: ByteBuffer): AudioWindow {
    check(data.remaining().toLong() == bytes) { "Unexpected audio model size" }
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update(data.duplicate())
    check(hash.digest().joinToString("") { "%02x".format(it) } == sha256) { "Invalid audio model" }
    val env = OrtEnvironment.getEnvironment()
    val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(if (this == AudioGraph.FRCRN) 2 else 1)
        options.setInterOpNumThreads(1)
        options.setCPUArenaAllocator(false)
        options.setMemoryPatternOptimization(false)
        env.createSession(data, options)
    }
    return OrtAudioWindow(session).apply { prepare(this@open) }
}

/**
 * Confined to one named processing worker. Reuse pinned tensors: NearField swaps two independent
 * banks of five caches every 16 ms. FRCRN sees only one fixed offline window, never past outputs.
 */
private class OrtAudioWindow(private val session: OrtSession) : AudioWindow {
    private val inputs = mutableMapOf<String, OnnxTensor>()
    private val outputs = mutableMapOf<String, OnnxTensor>()
    private val caches = mutableListOf<Pair<String, String>>()
    private lateinit var source: FloatBuffer
    private lateinit var estimate: FloatBuffer
    private var closed = false

    fun prepare(graph: AudioGraph) {
        var ready = false
        try {
            val waveform = longArrayOf(1, graph.samples.toLong())
            if (graph == AudioGraph.NEAR_FIELD) {
                source = bind(inputs, "wav_in", waveform)
                estimate = bind(outputs, "wav_out", waveform)
                for (i in 0 until 5) {
                    val shape = if (i < 2) waveform else longArrayOf(1, 48, 128)
                    val names = "cache_in_$i" to "cache_out_$i"
                    bind(inputs, names.first, shape)
                    bind(outputs, names.second, shape)
                    caches += names
                }
            } else {
                source = bind(inputs, "audio", waveform)
                estimate = bind(outputs, "enhanced", waveform)
            }
            check(inputs.keys == session.inputNames && outputs.keys == session.outputNames)
            ready = true
        } finally {
            if (!ready) close()
        }
    }

    private fun bind(tensors: MutableMap<String, OnnxTensor>, name: String, shape: LongArray): FloatBuffer {
        val count = shape.fold(1L, Long::times).toInt()
        val buffer = ByteBuffer.allocateDirect(count * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
        tensors[name] = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), buffer, shape)
        return buffer
    }

    override fun run(input: FloatArray): FloatArray {
        check(!closed)
        require(input.size == source.capacity() && input.all { it in -1f..1f })
        source.put(input).rewind()
        session.run(inputs, outputs).use { result -> check(result.size() == outputs.size) }
        for ((from, to) in caches) {
            val previous = inputs.getValue(from)
            inputs[from] = outputs.getValue(to)
            outputs[to] = previous
        }
        return FloatArray(input.size).also { estimate.get(it).rewind() }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            inputs.values.forEach { it.close() }
            outputs.values.forEach { it.close() }
        } finally {
            session.close()
        }
    }
}
