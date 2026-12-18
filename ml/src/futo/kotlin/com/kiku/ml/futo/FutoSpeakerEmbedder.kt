package com.kiku.ml.futo

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.kiku.core.SpeakerId
import com.kiku.core.Voiceprint
import com.kiku.ml.optional.OptionalEngine
import com.kiku.pipeline.speaker.Identification
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.SpeakerCluster
import com.kiku.pipeline.speaker.SpeakerIdentifier
import com.kiku.pipeline.speaker.SpeakerMatching
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.sqrt

/**
 * FUTO asr4all's speaker-verification head (`sv.onnx`) as Kiku's speaker-embedding runtime.
 *
 * The exported ONNX graph takes exactly 3 s of 16 kHz mono (`sv_pcm`, shape [1,48000]) and returns a
 * unit-norm 512-d embedding, so this adapter always feeds one 3 s window: the utterance is trimmed to 3 s or
 * zero-padded at the end, and the call is repeated per segment when a cluster has several. The external
 * weights file `asr4all.onnx.data` must sit next to the graph; ONNX Runtime resolves it from the model path.
 *
 * Compiled only with `-Pkiku.futo=true`; the default build has no ONNX Runtime dependency.
 */
class FutoSpeakerEmbedder(
    private val modelDirectory: File,
    override val modelId: String = "futo-asr4all-sv"
) : SpeakerIdentifier, OptionalEngine {

    override val id: String get() = "futo-sv"

    private val graph: File = File(modelDirectory, GRAPH)
    private val weights: File = File(modelDirectory, WEIGHTS)
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        onStatus("Loading the FUTO speaker head")
        if (!graph.isFile || !weights.isFile) {
            error("sv.onnx and asr4all.onnx.data must be installed together")
        }
        try {
            val environment = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            session = environment.createSession(graph.absolutePath, options)
            env = environment
            onProgress(1.0)
        } catch (failure: Exception) {
            throw IllegalStateException("FUTO speaker head failed to load", failure)
        }
    }

    override suspend fun embed(samples: FloatArray): FloatArray {
        val active = session ?: error("the FUTO speaker head is not prepared")
        val environment = env ?: OrtEnvironment.getEnvironment()
        val window = FloatArray(WINDOW_SAMPLES)
        val copied = minOf(samples.size, WINDOW_SAMPLES)
        samples.copyInto(window, 0, 0, copied)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(window), longArrayOf(1, WINDOW_SAMPLES.toLong()))
            .use { tensor ->
                active.run(mapOf(INPUT to tensor)).use { result ->
                    return normalise(extract(result.get(0).value))
                }
            }
    }

    override suspend fun identify(clusters: List<SpeakerCluster>, known: List<KnownSpeaker>): List<Identification> =
        clusters.map { cluster -> SpeakerMatching.match(cluster, known) }

    override fun enrol(person: SpeakerId, segments: List<FloatArray>, modelId: String, nowMs: Long): Voiceprint {
        error("enrolment runs through the prepared embedder, not the adapter")
    }

    override fun isDownloaded(): Boolean = graph.isFile && weights.isFile

    override fun download(onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit) {
        onFinished(IllegalStateException("the FUTO pack is downloaded through the Kiku model catalogue"))
    }

    override fun speakerIdentifier(): SpeakerIdentifier = this

    override fun close() {
        runCatching { session?.close() }
        session = null
    }

    private fun extract(value: Any): FloatArray {
        val rows = value as? Array<*> ?: error("unexpected sv output ${value::class.java.name}")
        val row = rows.firstOrNull() as? FloatArray ?: error("unexpected sv output row")
        return row
    }

    private fun normalise(vector: FloatArray): FloatArray {
        var sum = 0.0
        for (value in vector) sum += value.toDouble() * value
        val norm = sqrt(sum)
        if (norm == 0.0) return vector
        return FloatArray(vector.size) { (vector[it] / norm).toFloat() }
    }

    private companion object {
        const val GRAPH = "sv.onnx"
        const val WEIGHTS = "asr4all.onnx.data"
        const val INPUT = "sv_pcm"
        const val WINDOW_SAMPLES = 48_000
    }
}

/** Reflection entry point, reached through `OptionalEngines.create(context, "futo-sv", directory)`. */
object FutoFactory {

    @JvmStatic
    fun create(context: Context, id: String, directory: String?): OptionalEngine? = when (id) {
        "futo-sv" -> directory?.let { FutoSpeakerEmbedder(File(it)) }
        "futo-asr" -> directory?.let { FutoStreamingAsr(File(it)) }
        else -> null
    }
}
