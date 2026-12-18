package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineNeMoCtcModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.StreamingAsrSlot
import com.kiku.pipeline.asr.VadSegmenter
import java.io.File

/**
 * Streaming NeMo FastConformer CTC through sherpa-onnx: the catalogue's default `LIVE_ASR` pack
 * (`SHERPA_STREAMING_CTC`, `model.int8.onnx` + `tokens.txt`).
 *
 * The runtime's discriminator for this family is `nemo_ctc`; the catalogue pin is the 80 ms
 * `nemo-streaming-fast-conformer-ctc-en` int8 export (CC-BY-4.0). The adapter passes the model's metadata
 * through sherpa-onnx, so a mismatched export fails with the runtime's own "Expected streaming_model_type"
 * error rather than being mislabelled as a transducer.
 *
 * One recogniser is shared by [fork]s; each fork owns an independent `OnlineStream`. Decode calls are
 * serialised and the native model is released only when the last fork closes.
 */
class SherpaStreamingCtcAsr private constructor(
    private val shared: SharedOnlineModel,
    private val label: String,
    override val capabilities: AsrCapabilities,
) : StreamingAsrSlot {

    override val displayName: String get() = label
    private val stream = SharedOnlineStream(shared)

    @Volatile
    private var closed = false

    constructor(
        files: Map<String, File>,
        name: String = "sherpa-onnx streaming NeMo CTC",
        modelType: String = "nemo_ctc",
        numThreads: Int = 2,
        decodingMethod: String = "greedy_search",
        provider: String = "cpu"
    ) : this(
        shared = SharedOnlineModel(
            displayName = name,
            initialStatus = initialStatus(files, name),
            configuration = { ctcConfig(files, modelType, numThreads, decodingMethod, provider) }
        ),
        label = name,
        capabilities = AsrCapabilities(streaming = true)
    ) {
        require(REQUIRED_FILES.all { files.containsKey(it) }) {
            "streaming CTC files map is missing: ${REQUIRED_FILES.filterNot { files.containsKey(it) }}"
        }
    }

    /** An independent native decoder context on the same prepared model. */
    fun fork(displayName: String = "$label (fork)"): SherpaStreamingCtcAsr {
        shared.retain()
        return SherpaStreamingCtcAsr(shared, label = displayName, capabilities)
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

    override suspend fun finishSegment(): String = stream.finishSegment()

    override fun resetStream() = stream.reset()

    override suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions
    ): String = stream.transcribe(samples)

    override fun close() {
        if (closed) return
        closed = true
        stream.release()
        shared.release()
    }

    companion object {
        const val SAMPLE_RATE = VadSegmenter.SAMPLE_RATE_HZ
        val REQUIRED_FILES = listOf("model", "tokens")

        /** Named factory for callers that already hold a pack's files map and want `displayName`. */
        fun create(
            files: Map<String, File>,
            displayName: String = "sherpa-onnx streaming NeMo CTC",
            modelType: String = "nemo_ctc",
            numThreads: Int = 2,
            decodingMethod: String = "greedy_search"
        ): SherpaStreamingCtcAsr = SherpaStreamingCtcAsr(
            files = files,
            name = displayName,
            modelType = modelType,
            numThreads = numThreads,
            decodingMethod = decodingMethod
        )

        fun fromPaths(
            model: File,
            tokens: File,
            displayName: String = "sherpa-onnx streaming NeMo CTC",
            modelType: String = "nemo_ctc",
            numThreads: Int = 2,
            decodingMethod: String = "greedy_search"
        ): SherpaStreamingCtcAsr = SherpaStreamingCtcAsr(
            files = mapOf("model" to model, "tokens" to tokens),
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
                SlotStatus.Error("streaming CTC model files missing: ${missing.joinToString()}", "ASR_MODEL_MISSING")
            }
        }

        private fun ctcConfig(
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
                    "streaming CTC model files missing: " +
                        missing.joinToString { (key, file) -> "$key=${file.absolutePath}" }
                )
            }
            return OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0.0f),
                modelConfig = OnlineModelConfig(
                    neMoCtc = OnlineNeMoCtcModelConfig(model = files.getValue("model").absolutePath),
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
