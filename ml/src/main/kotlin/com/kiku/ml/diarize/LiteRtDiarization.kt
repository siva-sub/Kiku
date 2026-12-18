package com.kiku.ml.diarize

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.Environment
import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.diarize.BoundedAudioSource
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.diarize.LocalOverlapActivity
import com.kiku.pipeline.diarize.SpeakerClusterMap
import com.kiku.pipeline.diarize.SpeakerSpan
import com.kiku.pipeline.diarize.TurnEmbeddingWindow
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The catalogue's offline diarization pack: pyannote segmentation 3.0 plus WeSpeaker ResNet34, both LiteRT.
 *
 * pyannote's streaming head produces local speaker turns. The same voice can change local index between
 * windows, so each turn is embedded with the real WeSpeaker model and the embeddings are clustered in arrival
 * order ([SpeakerClusterMap]); cluster 0 is `Them`, cluster 1 is `Speaker 2`. That is the two-model split
 * ADR-0006 names, not an energy heuristic or a fabricated embedding.
 *
 * [labelSource] is the production path: it reads a random-access [AudioSource] one second at a time for
 * segmentation and at most [TurnEmbeddingWindow.MAX_SAMPLES] per turn for embedding, so a meeting of any
 * length is never materialised as one `FloatArray`. [labelSession] keeps the frozen whole-session signature
 * by delegating to it.
 *
 * A turn shorter than [minTurnMs] is not embedded; a degenerate embedding is skipped rather than assigned to
 * the nearest voice. Runs on the offline worker after the live model is closed.
 */
class LiteRtDiarization(
    private val pyannoteModel: File,
    private val weSpeakerModel: File,
    override val displayName: String = "LiteRT pyannote-seg + WeSpeaker",
    private val accelerator: Accelerator = Accelerator.CPU,
    private val numThreads: Int = 2,
    private val environment: Environment? = null,
    // Measured on the CPH2663: same-speaker LiteRT WeSpeaker cosine sits at 0.67-0.77, so 0.7 spawned a new
    // cluster for the same voice (DER 34.6 %, 25 % confusion). At 0.5 the phone run scores DER 18.1 %.
    private val clusterThreshold: Double = 0.5,
    private val minTurnMs: Long = 500,
    private val weSpeakerId: String = "wespeaker-resnet34-fp32-litert",
) : DiarizationSlot {

    private val segmentation = LiteRtPyannoteSegmentation(
        model = pyannoteModel,
        accelerator = accelerator,
        numThreads = numThreads,
        environment = environment
    )
    private val weSpeaker = LiteRtWeSpeaker(
        model = weSpeakerModel,
        modelId = weSpeakerId,
        accelerator = accelerator,
        numThreads = numThreads,
        environment = environment
    )

    @Volatile
    private var state: SlotStatus = initialStatus()

    override fun status(): SlotStatus = state

    @Suppress("TooGenericExceptionCaught")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        val missing = listOf(pyannoteModel, weSpeakerModel).filterNot { it.isFile }
        if (missing.isNotEmpty()) {
            val reason = "LiteRT diarization model files missing: ${missing.joinToString { it.absolutePath }}"
            state = SlotStatus.Error(reason, "DIARIZATION_MODEL_MISSING")
            error(reason)
        }
        onStatus("Loading $displayName")
        segmentation.prepare(onStatus, { })
        try {
            weSpeaker.prepare(onStatus, { })
            state = SlotStatus.Ready
            onProgress(1.0)
        } catch (error: Exception) {
            // Native loaders throw several exception types; every failure must close the other graph.
            segmentation.close()
            state = SlotStatus.Error(
                "LiteRT diarization failed to load: ${error.message ?: error::class.simpleName}",
                "DIARIZATION_LOAD_FAILED"
            )
            throw error
        }
    }

    /**
     * Label a whole session when its PCM is already in memory. Delegates to [labelSource] so the in-memory and
     * tape paths run the same bounded graph sequence; turn windows longer than the model's 3 s input are read
     * from the first samples only, exactly the frames the old whole-turn path would have cropped to.
     */
    override suspend fun labelSession(samples: FloatArray, segments: List<LongRange>): List<SpeakerSpan> {
        if (samples.isEmpty()) return emptyList()
        return labelSource(FloatArrayAudioSource(samples), segments)
    }

    /**
     * Label a whole session from a random-access [source] without loading its PCM into one array.
     *
     * The pyannote pass carries its LSTM state across 1-second chunks and keeps only turns. Each turn is then
     * embedded from a bounded window ([TurnEmbeddingWindow]) and assigned by the one [SpeakerClusterMap] for
     * the session, fed in first-heard turn order, so a voice keeps its structural label for the whole meeting.
     * [segments] are the saved VAD spans in samples; the returned spans are clipped to exactly those ranges,
     * which is what makes attribution to the stored transcript ids exact.
     */
    suspend fun labelSource(
        source: AudioSource,
        segments: List<LongRange>,
        includeOverlap: Boolean = false,
    ): List<SpeakerSpan> {
        if (source.sampleCount <= 0L) return emptyList()
        val bounded = BoundedAudioSource(source, TurnEmbeddingWindow.MAX_SAMPLES)
        val sampleCount = bounded.sampleCount
        val localTurns = segmentation.turns(bounded)
        val overlap = if (includeOverlap) LocalOverlapActivity.spans(localTurns) else emptyList()
        val turns = localTurns.filter { it.durationMs >= minTurnMs }
            .sortedWith(compareBy({ it.startMs }, { it.localSpeaker }))

        val clusters = SpeakerClusterMap(clusterThreshold)
        val spans = mutableListOf<SpeakerSpan>()
        for (turn in turns) {
            currentCoroutineContext().ensureActive()
            val solo = if (includeOverlap) LocalOverlapActivity.exclusive(turn.startMs, turn.endMs, overlap)
                else turn.startMs until turn.endMs
            val start = (solo.first * SAMPLES_PER_MS).coerceIn(0L, sampleCount)
            val end = ((solo.last + 1) * SAMPLES_PER_MS).coerceIn(start, sampleCount)
            if (includeOverlap && (end - start) / SAMPLES_PER_MS < minTurnMs) continue
            val window = TurnEmbeddingWindow.forTurn(start, end) ?: continue
            val count = (window.last - window.first + 1).toInt()
            val samples = bounded.read(window.first, count)
            require(samples.size == count) {
                "audio source returned ${samples.size} of $count samples for turn ${turn.startMs}..${turn.endMs}"
            }
            val cluster = clusters.assign(weSpeaker.embed(samples))
            if (cluster >= 0) {
                spans += SpeakerSpan(turn.startMs, turn.endMs, SpeakerLabel.forCluster(cluster))
            }
        }
        return clipToVad(mergeAdjacent(spans) + overlap, segments, sampleCount)
    }

    override fun close() {
        segmentation.close()
        weSpeaker.close()
        state = SlotStatus.Error("LiteRT diarization is closed", "DIARIZATION_CLOSED")
    }

    private fun mergeAdjacent(spans: List<SpeakerSpan>): List<SpeakerSpan> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedBy { it.startMs }
        val merged = mutableListOf<SpeakerSpan>()
        for (span in sorted) {
            val previous = merged.lastOrNull()
            if (previous != null && previous.speaker == span.speaker && span.startMs <= previous.endMs + MERGE_GAP_MS) {
                merged[merged.lastIndex] = previous.copy(endMs = maxOf(previous.endMs, span.endMs))
            } else {
                merged += span
            }
        }
        return merged
    }

    private fun clipToVad(spans: List<SpeakerSpan>, segments: List<LongRange>, sampleCount: Long): List<SpeakerSpan> {
        // Keep the graph's millisecond resolution; round inward at the actual waveform and VAD ends.
        val sampleEndMs = sampleCount / SAMPLES_PER_MS
        val vad = if (segments.isEmpty()) listOf(0L to sampleEndMs) else segments.filterNot { it.isEmpty() }.map {
            val first = it.first.coerceIn(0L, sampleCount)
            val end = it.last.coerceIn(-1L, sampleCount - 1) + 1
            (first / SAMPLES_PER_MS + if (first % SAMPLES_PER_MS != 0L) 1L else 0L) to end / SAMPLES_PER_MS
        }
        return spans.flatMap { span ->
            vad.mapNotNull { (first, endExclusive) ->
                val start = maxOf(span.startMs, first)
                val end = minOf(span.endMs, endExclusive)
                if (end > start) SpeakerSpan(start, end, span.speaker) else null
            }
        }.sortedBy { it.startMs }
    }

    private fun initialStatus(): SlotStatus {
        val missing = listOf(pyannoteModel, weSpeakerModel).filterNot { it.isFile }
        return if (missing.isEmpty()) {
            SlotStatus.Error("$displayName is present but not loaded", "DIARIZATION_NOT_PREPARED")
        } else {
            SlotStatus.Error(
                "LiteRT diarization model files missing: ${missing.joinToString { it.absolutePath }}",
                "DIARIZATION_MODEL_MISSING"
            )
        }
    }

    companion object {
        const val PYANNOTE_PACK_KEY = "pyannote-segmentation.tflite"
        const val WESPEAKER_PACK_KEY = "wespeaker-resnet34.tflite"
        private const val SAMPLE_RATE = 16_000L
        private const val SAMPLES_PER_MS = SAMPLE_RATE / 1_000L
        private const val MERGE_GAP_MS = 100L

        fun fromPack(
            files: Map<String, File>,
            displayName: String = "LiteRT pyannote-seg + WeSpeaker",
            accelerator: Accelerator = Accelerator.CPU,
            numThreads: Int = 2,
            environment: Environment? = null,
            clusterThreshold: Double = 0.7,
            minTurnMs: Long = 500,
            weSpeakerId: String = "wespeaker-resnet34-fp32-litert"
        ): LiteRtDiarization = LiteRtDiarization(
            pyannoteModel = requireNotNull(files[PYANNOTE_PACK_KEY]) {
                "diarization pack is missing $PYANNOTE_PACK_KEY"
            },
            weSpeakerModel = requireNotNull(files[WESPEAKER_PACK_KEY]) {
                "diarization pack is missing $WESPEAKER_PACK_KEY"
            },
            displayName = displayName,
            accelerator = accelerator,
            numThreads = numThreads,
            environment = environment,
            clusterThreshold = clusterThreshold,
            minTurnMs = minTurnMs,
            weSpeakerId = weSpeakerId
        )
    }
}
