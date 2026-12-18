package com.kiku.ml.futo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.google.gson.JsonParser
import com.kiku.core.SlotStatus
import com.kiku.ml.optional.OptionalEngine
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.StreamingAsrSlot
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger

/**
 * FUTO asr4all's cache-aware streaming CTC graph (`stream_c16r4.onnx`) as a Kiku live recogniser.
 *
 * The graph takes a 27,520-sample window plus two cache tensors and commits 16 frames (10,240 samples) per
 * call; it is the only genuinely streaming ASR candidate in the bake-off. This adapter keeps the caches, the
 * pending audio and the decoded tokens per fork, so the microphone and remote streams cannot contaminate each
 * other's decoder state. Kiku's VAD decides segment boundaries; the adapter reports no endpoint of its own.
 *
 * The graph needs `stream_c16r4.onnx`, its shared `asr4all.onnx.data` and `metadata.json` in one directory.
 * Compiled only with `-Pkiku.futo=true`.
 */
class FutoStreamingAsr private constructor(
    private val directory: File,
    override val displayName: String,
    private val session: OrtSession,
    private val environment: OrtEnvironment,
    private val vocabulary: List<String>,
    private val blankId: Int,
    private val samplesPerFrame: Int,
    private val windowSamples: Int,
    private val hopSamples: Int,
    private val filterCache: Int,
    private val attnCache: Int,
    private val refs: AtomicInteger
) : StreamingAsrSlot, OptionalEngine {

    override val id: String get() = "futo-asr"

    constructor(directory: File, displayName: String = "FUTO asr4all streaming CTC") : this(
        directory,
        displayName,
        session = openSession(directory),
        environment = OrtEnvironment.getEnvironment(),
        vocabulary = metadata(directory).vocabulary,
        blankId = metadata(directory).blankId,
        samplesPerFrame = metadata(directory).samplesPerFrame,
        windowSamples = metadata(directory).windowSamples,
        hopSamples = metadata(directory).hopSamples,
        filterCache = metadata(directory).filterCache,
        attnCache = metadata(directory).attnCache,
        refs = AtomicInteger(1)
    )

    private data class Metadata(
        val vocabulary: List<String>,
        val blankId: Int,
        val samplesPerFrame: Int,
        val windowSamples: Int,
        val hopSamples: Int,
        val filterCache: Int,
        val attnCache: Int
    )

    @Volatile
    private var state: SlotStatus = SlotStatus.Error("the FUTO asr graph is not prepared", "FUTO_ASR_UNPREPARED")

    private var filter = FloatArray(filterCache)
    private var attn = FloatArray(attnCache)
    private var pending = FloatArray(windowSamples * 2)
    private var pendingSize = 0
    private var tokens = StringBuilder()
    private var lastEmitted = blankId
    private var open = false

    override val capabilities: AsrCapabilities = AsrCapabilities(streaming = true)

    override fun status(): SlotStatus = state

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        onStatus("Loading the FUTO streaming graph")
        state = SlotStatus.Ready
        onProgress(1.0)
    }

    override fun startStream() {
        filter = FloatArray(filterCache)
        attn = FloatArray(attnCache)
        pendingSize = 0
        tokens = StringBuilder()
        lastEmitted = blankId
        open = true
    }

    override suspend fun accept(samples: FloatArray): String {
        if (!open) startStream()
        append(samples)
        while (pendingSize >= windowSamples) {
            step(pending, 0)
            consume(hopSamples)
        }
        return tokens.toString()
    }

    override fun isEndpoint(): Boolean = false

    override suspend fun finishSegment(): String {
        if (!open) return tokens.toString()
        // Advance the stream through four hop positions past the audio, zero-padding the windows: replaying the
        // same tail would duplicate words, and stopping at the last full window truncates the final word.
        var consumed = 0
        repeat(FLUSH_WINDOWS) {
            val window = FloatArray(windowSamples)
            val from = consumed.coerceAtMost(pendingSize)
            val available = (pendingSize - from).coerceIn(0, windowSamples)
            if (available > 0) pending.copyInto(window, 0, from, from + available)
            step(window, 0)
            consumed += hopSamples
        }
        val text = tokens.toString().trim()
        pendingSize = 0
        tokens = StringBuilder()
        open = false
        return text
    }

    override fun resetStream() {
        filter = FloatArray(filterCache)
        attn = FloatArray(attnCache)
        pendingSize = 0
        tokens = StringBuilder()
        lastEmitted = blankId
        open = false
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        startStream()
        accept(samples)
        return finishSegment()
    }

    /** One extra decoder state over the same loaded graphs, for the other captured stream. */
    override fun fork(): FutoStreamingAsr {
        refs.incrementAndGet()
        return FutoStreamingAsr(
            directory, displayName, session, environment, vocabulary, blankId, samplesPerFrame,
            windowSamples, hopSamples, filterCache, attnCache, refs
        )
    }

    override fun isDownloaded(): Boolean =
        File(directory, "stream_c16r4.onnx").isFile &&
            File(directory, "asr4all.onnx.data").isFile &&
            File(directory, "metadata.json").isFile

    override fun download(onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit) {
        onFinished(IllegalStateException("the FUTO ASR pack is downloaded through the Kiku model catalogue"))
    }

    override fun asrSlot(): AsrSlot = this

    override fun close() {
        if (refs.decrementAndGet() == 0) {
            runCatching { session.close() }
        }
        state = SlotStatus.Error("the FUTO asr graph is closed", "FUTO_ASR_CLOSED")
    }

    private fun append(samples: FloatArray) {
        if (pendingSize + samples.size > pending.size) {
            val bigger = FloatArray(maxOf(pending.size * 2, pendingSize + samples.size))
            pending.copyInto(bigger, 0, 0, pendingSize)
            pending = bigger
        }
        samples.copyInto(pending, pendingSize)
        pendingSize += samples.size
    }

    private fun consume(count: Int) {
        val consumed = minOf(count, pendingSize)
        pending.copyInto(pending, 0, consumed, pendingSize)
        pendingSize -= consumed
    }

    private fun step(window: FloatArray, offset: Int) {
        val pcm = window.copyOfRange(offset, offset + windowSamples)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(pcm), longArrayOf(1, windowSamples.toLong()))
            .use { pcmTensor ->
                OnnxTensor.createTensor(environment, FloatBuffer.wrap(filter), longArrayOf(filterCache.toLong()))
                    .use { filterTensor ->
                        OnnxTensor.createTensor(environment, FloatBuffer.wrap(attn), longArrayOf(attnCache.toLong()))
                            .use { attnTensor ->
                                session.run(
                                    mapOf(
                                        "stream_c16r4_pcm" to pcmTensor,
                                        "filter_cache" to filterTensor,
                                        "attn_cache" to attnTensor
                                    )
                                ).use { result ->
                                    val logits = result.get(0).value as Array<Array<FloatArray>>
                                    filter = result.get(1).value as FloatArray
                                    attn = result.get(2).value as FloatArray
                                    decode(logits[0])
                                }
                            }
                    }
            }
    }

    private fun decode(frames: Array<FloatArray>) {
        for (frame in frames) {
            var best = 0
            for (index in frame.indices) if (frame[index] > frame[best]) best = index
            if (best == blankId) {
                lastEmitted = blankId
            } else if (best != lastEmitted) {
                tokens.append(vocabulary.getOrElse(best) { "" })
                lastEmitted = best
            }
        }
    }

    private companion object {
        const val FLUSH_WINDOWS = 4
        const val GRAPH = "stream_c16r4.onnx"

        fun openSession(directory: File): OrtSession {
            val graph = File(directory, GRAPH)
            require(graph.isFile) { "$GRAPH is not installed" }
            val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            return OrtEnvironment.getEnvironment().createSession(graph.absolutePath, options)
        }

        fun metadata(directory: File): Metadata {
            val file = File(directory, "metadata.json")
            require(file.isFile) { "metadata.json is not installed next to $GRAPH" }
            val root = JsonParser.parseString(file.readText()).asJsonObject
            val vocabulary = root.getAsJsonArray("vocab").map { it.asString }
            val blank = root.get("blank_id").asInt
            val streaming = root.getAsJsonObject("streaming")
            val samplesPerFrame = streaming.get("samples_per_frame").asInt
            val tier = root.getAsJsonObject("tiers").getAsJsonObject(root.get("default_tier").asString)
            val windowFrames = tier.get("window_frames").asInt
            val lookahead = tier.get("lookahead_frames").asInt
            return Metadata(
                vocabulary = vocabulary,
                blankId = blank,
                samplesPerFrame = samplesPerFrame,
                windowSamples = tier.get("window_samples").asInt,
                hopSamples = (windowFrames - lookahead) * samplesPerFrame,
                filterCache = streaming.get("filter_cache_numel").asInt,
                attnCache = streaming.get("attn_cache_numel").asInt
            )
        }
    }
}
