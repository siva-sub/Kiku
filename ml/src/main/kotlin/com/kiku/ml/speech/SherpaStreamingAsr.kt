package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.StreamingAsrSlot
import com.kiku.pipeline.asr.VadSegmenter
import java.io.File

/**
 * Cache-aware streaming transducer through sherpa-onnx (ADR-0004/0011): the live transcript's model.
 *
 * [modelType] is the runtime's own discriminator:
 * - `nemo_transducer` — Nemotron 3.5 ASR Streaming 0.6B and NVIDIA NeMo transducer exports;
 * - `nemo_parakeet_unified_streaming` — Parakeet Unified's streaming mode;
 * - `transducer` — icefall transducer exports.
 *
 * Nemotron 3.5 is Experimental pending OpenMDW-1.1 review (ADR-0012); the permissive streaming alternative
 * researched for the catalogue is Parakeet Unified (CC-BY-4.0), not a 2023 zipformer.
 *
 * One prepared recogniser is shared by [fork]s; each fork owns an independent `OnlineStream`. Calls are
 * serialised inside the shared model and the last fork to close releases the native recogniser, so ME and THEM
 * can be decoded concurrently without loading the large model twice.
 *
 * It exposes no decoder-prompt API, so [AsrOptions.biasingStrings] is not advertised and `previousContext` is
 * ignored rather than approximated with hotword biasing. Word timestamps are never fabricated
 * ([AsrCapabilities.wordTiming] is false).
 */
class SherpaStreamingAsr private constructor(
    private val shared: SharedOnlineModel,
    private val label: String,
    override val capabilities: AsrCapabilities,
    private val tailSamples: Int,
) : StreamingAsrSlot {

    override val displayName: String get() = label
    private val stream = SharedOnlineStream(shared)

    @Volatile
    private var closed = false

    constructor(
        files: Map<String, File>,
        name: String = "sherpa-onnx streaming transducer",
        modelType: String = "nemo_transducer",
        numThreads: Int = 2,
        decodingMethod: String = "greedy_search",
        provider: String = "cpu",
        blankPenalty: Float = 0f,
        tailSamples: Int = 0
    ) : this(
        shared = SharedOnlineModel(
            displayName = name,
            initialStatus = initialStatus(files, name),
            configuration = { transducerConfig(files, modelType, numThreads, decodingMethod, provider).apply {
                this.blankPenalty = blankPenalty
                if (decodingMethod == "modified_beam_search") maxActivePaths = 4
            } }
        ),
        label = name,
        tailSamples = tailSamples,
        capabilities = AsrCapabilities(streaming = true)
    ) {
        require(REQUIRED_FILES.all { files.containsKey(it) }) {
            "streaming ASR files map is missing: ${REQUIRED_FILES.filterNot { files.containsKey(it) }}"
        }
    }

    /** An independent native decoder context on the same prepared model. */
    override fun fork() = fork("$label (fork)")

    fun fork(displayName: String): SherpaStreamingAsr {
        shared.retain()
        return SherpaStreamingAsr(shared, displayName, capabilities, tailSamples)
    }

    override fun status(): SlotStatus = shared.status()

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        if (closed) {
            shared.retain()
            closed = false
        }
        shared.prepare(onStatus, onProgress)
    }

    override fun startStream() = stream.start()

    override suspend fun accept(samples: FloatArray): String = stream.accept(samples)

    override fun isEndpoint(): Boolean = stream.isEndpoint()

    override suspend fun finishSegment(): String {
        // Model lookahead, never appended to the tape, evidence or transcript clock.
        if (tailSamples > 0) stream.accept(FloatArray(tailSamples))
        return stream.finishSegment()
    }

    override fun finalPieces() = stream.pieces

    override fun resetStream() = stream.reset()

    override suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions
    ): String = stream.transcribe(if (tailSamples > 0) samples.copyOf(samples.size + tailSamples) else samples)

    override fun close() {
        if (closed) return
        closed = true
        stream.release()
        shared.release()
    }

    companion object {
        const val SAMPLE_RATE = VadSegmenter.SAMPLE_RATE_HZ
        val REQUIRED_FILES = listOf("encoder", "decoder", "joiner", "tokens")

        /** Named factory for callers that already hold a pack's files map and want `displayName`. */
        fun create(
            files: Map<String, File>,
            displayName: String = "sherpa-onnx streaming transducer",
            modelType: String = "nemo_transducer",
            numThreads: Int = 2,
            decodingMethod: String = "greedy_search"
        ): SherpaStreamingAsr = SherpaStreamingAsr(
            files = files,
            name = displayName,
            modelType = modelType,
            numThreads = numThreads,
            decodingMethod = decodingMethod
        )

        fun fromPaths(
            encoder: File,
            decoder: File,
            joiner: File,
            tokens: File,
            displayName: String = "sherpa-onnx streaming transducer",
            modelType: String = "nemo_transducer",
            numThreads: Int = 2,
            decodingMethod: String = "greedy_search"
        ): SherpaStreamingAsr = SherpaStreamingAsr(
            files = mapOf(
                "encoder" to encoder,
                "decoder" to decoder,
                "joiner" to joiner,
                "tokens" to tokens
            ),
            name = displayName,
            modelType = modelType,
            numThreads = numThreads,
            decodingMethod = decodingMethod
        )

        private fun initialStatus(files: Map<String, File>, displayName: String): SlotStatus {
            val missing = REQUIRED_FILES.mapNotNull { key ->
                files[key]?.takeUnless { it.isFile }?.let { key }
            }
            return if (missing.isEmpty()) {
                SlotStatus.Error("$displayName is present but not loaded", "ASR_NOT_PREPARED")
            } else {
                SlotStatus.Error("streaming ASR model files missing: ${missing.joinToString()}", "ASR_MODEL_MISSING")
            }
        }

        private fun transducerConfig(
            files: Map<String, File>,
            modelType: String,
            numThreads: Int,
            decodingMethod: String,
            provider: String
        ): OnlineRecognizerConfig {
            val missing = REQUIRED_FILES.mapNotNull { key ->
                files[key]?.takeUnless { it.isFile }?.let { key to it }
            }
            if (missing.isNotEmpty()) {
                error(
                    "streaming ASR model files missing: " +
                        missing.joinToString { (key, file) -> "$key=${file.absolutePath}" }
                )
            }
            return OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0.0f),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = files.getValue("encoder").absolutePath,
                        decoder = files.getValue("decoder").absolutePath,
                        joiner = files.getValue("joiner").absolutePath
                    ),
                    tokens = files.getValue("tokens").absolutePath,
                    numThreads = numThreads,
                    debug = false,
                    provider = provider,
                    modelType = modelType
                ),
                decodingMethod = decodingMethod,
                enableEndpoint = true
            )
        }
    }
}
