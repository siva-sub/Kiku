package com.kiku.ml.diarize

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.diarize.ArrivalOrderLabels
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.diarize.SpeakerSpan
import java.io.File

/**
 * Offline speaker diarization through sherpa-onnx: pyannote-seg 3.0 for local speaker activity plus a
 * speaker-embedding ONNX model (CAM++ or a WeSpeaker export) for clustering.
 *
 * This is the working optional diarizer supported by the vendored runtime. It is *not* the LiteRT
 * WeSpeaker + pyannote `.tflite` stack ADR-0006 names as the default: the LiteRT pyannote segmentation
 * artefact's exact input window and powerset output layout are not evidenced anywhere in this repository, so
 * implementing that path from guesses would produce silently wrong labels. [com.kiku.ml.diarize.LiteRtWeSpeaker]
 * covers the speaker-embedding half with a real LiteRT run; see the final speech report for the blocked
 * pyannote piece.
 *
 * Cluster labels are assigned by arrival order through [ArrivalOrderLabels], never by raw cluster index.
 * Runs on the offline worker after the live model is closed; not thread-safe.
 */
class SherpaOfflineDiarization(
    private val segmentationModel: File,
    private val embeddingModel: File,
    override val displayName: String = "sherpa-onnx pyannote-seg + speaker embedding",
    private val numThreads: Int = 1,
    private val clusterThreshold: Float = 0.5f,
    private val minDurationOn: Float = 0f,
    private val minDurationOff: Float = 0f
) : DiarizationSlot {

    @Volatile
    private var diarization: OfflineSpeakerDiarization? = null

    @Volatile
    private var state: SlotStatus = initialStatus()

    override fun status(): SlotStatus = state

    // Native loaders throw a mix of exceptions; every failure must become a named SlotStatus.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        val missing = listOf(segmentationModel, embeddingModel).filterNot { it.isFile }
        if (missing.isNotEmpty()) {
            val reason = "diarization model files missing: ${missing.joinToString { it.absolutePath }}"
            state = SlotStatus.Error(reason, "DIARIZATION_MODEL_MISSING")
            error(reason)
        }
        onStatus("Loading $displayName")
        val config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(
                    model = segmentationModel.absolutePath
                ),
                numThreads = numThreads,
                debug = false,
                provider = "cpu"
            ),
            embedding = SpeakerEmbeddingExtractorConfig(
                model = embeddingModel.absolutePath,
                numThreads = numThreads,
                debug = false,
                provider = "cpu"
            ),
            clustering = FastClusteringConfig(
                numClusters = -1,
                threshold = clusterThreshold,
                computeConfidence = true
            ),
            minDurationOn = minDurationOn,
            minDurationOff = minDurationOff
        )
        try {
            diarization = OfflineSpeakerDiarization(null, config)
            state = SlotStatus.Ready
            onProgress(1.0)
        } catch (error: Exception) {
            state = SlotStatus.Error(
                "diarization failed to load: ${error.message ?: error::class.simpleName}",
                "DIARIZATION_LOAD_FAILED"
            )
            throw error
        }
    }

    override suspend fun labelSession(samples: FloatArray, segments: List<LongRange>): List<SpeakerSpan> {
        if (samples.isEmpty()) return emptyList()
        val active = diarization ?: error("diarization is not prepared")
        val raw = active.process(samples).sortedBy { it.start }
        if (raw.isEmpty()) return emptyList()

        val labels = ArrivalOrderLabels.assign(raw.map { it.speaker })
        val detected = raw.map { segment ->
            SpeakerSpan(
                startMs = (segment.start * 1_000.0).toLong(),
                endMs = (segment.end * 1_000.0).toLong(),
                speaker = labels.getValue(segment.speaker)
            )
        }

        if (segments.isEmpty()) return detected
        // Clip to the VAD spans so a label exists only where the ASR actually saw speech. This is the exact
        // alignment the frozen interface promises, not proximity-based inference.
        val vadRanges = segments.map { it.toMsRange() }
        return detected.flatMap { segment ->
            vadRanges.mapNotNull { vad ->
                val start = maxOf(segment.startMs, vad.first)
                val end = minOf(segment.endMs, vad.last)
                if (end > start) SpeakerSpan(start, end, segment.speaker) else null
            }
        }.sortedBy { it.startMs }
    }

    override fun close() {
        diarization?.release()
        diarization = null
        state = SlotStatus.Error("diarization is closed", "DIARIZATION_CLOSED")
    }

    private fun LongRange.toMsRange(): LongRange {
        val startMs = first * 1_000L / SAMPLE_RATE
        val endMs = (last + 1) * 1_000L / SAMPLE_RATE
        return startMs until endMs
    }

    private fun initialStatus(): SlotStatus {
        val missing = listOf(segmentationModel, embeddingModel).filterNot { it.isFile }
        return if (missing.isEmpty()) {
            SlotStatus.Error("diarization is present but not loaded", "DIARIZATION_NOT_PREPARED")
        } else {
            SlotStatus.Error(
                "diarization model files missing: ${missing.joinToString { it.absolutePath }}",
                "DIARIZATION_MODEL_MISSING"
            )
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000L
    }
}
