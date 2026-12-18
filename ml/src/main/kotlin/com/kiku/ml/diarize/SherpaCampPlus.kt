package com.kiku.ml.diarize

import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.kiku.core.SpeakerId
import com.kiku.core.Voiceprint
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.speaker.EnrolmentPolicy
import com.kiku.pipeline.speaker.Identification
import com.kiku.pipeline.speaker.KnownSpeaker
import com.kiku.pipeline.speaker.SpeakerCluster
import com.kiku.pipeline.speaker.SpeakerIdentifier
import com.kiku.pipeline.speaker.SpeakerMatching
import java.io.File
import kotlin.math.sqrt

/**
 * The bilingual 3D-Speaker CAM++ extractor uses the same voice space regardless of the ASR language.
 * Sherpa reads the feature recipe from the verified graph; feed it mono PCM, not WeSpeaker features.
 * Confined to the caller’s serial inference worker. Each call owns one native stream of at most one
 * VAD span, even when a final transcript line covers a much longer interval.
 */
class SherpaCampPlus(private val model: File, override val modelId: String) : SpeakerIdentifier {
    private var extractor: SpeakerEmbeddingExtractor? = null

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        check(extractor == null) { "CAM++ is already prepared" }
        check(model.isFile) { "CAM++ speaker model missing" }
        onStatus("Loading CAM++ speaker model")
        val config = SpeakerEmbeddingExtractorConfig(model = model.absolutePath, numThreads = 1)
        val opened = SpeakerEmbeddingExtractor(null, config)
        try {
            check(opened.dim() == DIMENSIONS) { "Unexpected CAM++ embedding dimension" }
            onProgress(1.0)
            extractor = opened
        } finally {
            if (extractor == null) opened.release()
        }
    }

    override suspend fun embed(samples: FloatArray): FloatArray = extract(window(samples))

    override fun enrol(person: SpeakerId, segments: List<FloatArray>, modelId: String, nowMs: Long): Voiceprint {
        require(modelId == this.modelId) { "Cannot enrol a voice under another model" }
        val takes = segments.mapIndexed { index, segment ->
            val samples = window(segment)
            EnrolmentPolicy.Sample(index, samples.size * 1_000L / VadSegmenter.SAMPLE_RATE_HZ, extract(samples))
        }
        return EnrolmentPolicy.build(takes).voiceprint(person, modelId, nowMs)
    }

    override suspend fun identify(
        clusters: List<SpeakerCluster>,
        known: List<KnownSpeaker>
    ): List<Identification> {
        val compatible = known.filter {
            it.print.modelId == modelId && it.print.spread.isFinite() && it.print.embedding.isUsable()
        }
        return clusters.map { cluster ->
            if (cluster.embedding.isUsable()) SpeakerMatching.match(cluster, compatible) else Identification.Unknown
        }
    }

    override fun close() {
        extractor?.release()
        extractor = null
    }

    private fun window(samples: FloatArray): FloatArray {
        if (samples.size <= VadSegmenter.MAX_SEGMENT_SAMPLES) return samples
        val start = (samples.size - VadSegmenter.MAX_SEGMENT_SAMPLES) / 2
        return samples.copyOfRange(start, start + VadSegmenter.MAX_SEGMENT_SAMPLES)
    }

    private fun extract(samples: FloatArray): FloatArray {
        val active = checkNotNull(extractor) { "CAM++ is not prepared" }
        require(samples.isNotEmpty() && samples.all { it.isFinite() }) { "Invalid CAM++ input" }
        val stream = active.createStream()
        try {
            stream.acceptWaveform(samples, VadSegmenter.SAMPLE_RATE_HZ)
            stream.inputFinished()
            check(active.isReady(stream)) { "Not enough speech for CAM++" }
            return normalizeCampPlusEmbedding(active.compute(stream))
        } finally {
            stream.release()
        }
    }
}

// output_dim from the ZH/EN advanced ONNX metadata, checked 2026-12-18:
// https://huggingface.co/csukuangfj/speaker-embedding-models/tree/7829dca2f727a909e19d85983779c16db91a8f98
private const val DIMENSIONS = 192

private fun FloatArray.isUsable(): Boolean = size == DIMENSIONS && all { it.isFinite() } && any { it != 0f }

/** Sherpa returns the graph output, not a unit vector. Never persist a degenerate embedding. */
internal fun normalizeCampPlusEmbedding(raw: FloatArray): FloatArray {
    require(raw.isUsable()) { "Invalid CAM++ speaker embedding" }
    val norm = sqrt(raw.sumOf { it.toDouble() * it })
    return FloatArray(DIMENSIONS) { (raw[it] / norm).toFloat() }
}
