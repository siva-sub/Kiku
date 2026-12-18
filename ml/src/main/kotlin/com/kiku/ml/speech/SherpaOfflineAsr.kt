package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.TimedAsrSlot
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.transcript.TimedTranscription
import com.kiku.pipeline.transcript.TokenWords
import java.io.File

/**
 * Offline transducer through sherpa-onnx (ADR-0004/0011): the accuracy-tier final pass.
 *
 * Parakeet Ultra and Parakeet TDT v3 int8 exports use [modelType] `nemo_transducer`; an icefall transducer
 * uses `transducer` and may need [bpeVocab]. Parakeet Ultra's community ONNX export stays Experimental until
 * the instrumented inference test validates it on real audio (ADR-0012). The model is loaded here and called
 * once per VAD span, so the live model can be fully closed first (ADR-0005).
 *
 * `previousContext` is accepted by the frozen [AsrSlot] contract but ignored: sherpa-onnx exposes no decoder
 * prompt for this family, and turning prior words into hotword biasing would change the decoder rather than
 * prime it. Word timings are not returned by [AsrSlot.transcribe], and no word timestamps are fabricated.
 *
 * Runs on the session's single final-pass worker. Not thread-safe.
 */
class SherpaOfflineAsr(
    files: Map<String, File>,
    override val displayName: String = "sherpa-onnx offline transducer",
    private val modelType: String = "nemo_transducer",
    private val numThreads: Int = 2,
    private val decodingMethod: String = "greedy_search",
    private val modelingUnit: String = "bpe",
    private val bpeVocab: File? = null,
    private val provider: String = "cpu"
) : TimedAsrSlot {

    private val files = files.toMap()

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    @Volatile
    private var state: SlotStatus = initialStatus()

    init {
        val missing = REQUIRED_FILES.filterNot { this.files.containsKey(it) }
        require(missing.isEmpty()) { "offline ASR files map is missing: ${missing.joinToString()}" }
    }

    override val capabilities: AsrCapabilities = AsrCapabilities()

    override fun status(): SlotStatus = state

    // Native loaders throw a mix of exceptions; every failure must become a named SlotStatus.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        val missing = REQUIRED_FILES.mapNotNull { key -> files[key]?.takeUnless { it.isFile }?.let { key to it } }
        if (missing.isNotEmpty()) {
            val reason = missing.joinToString { (key, file) -> "$key=${file.absolutePath}" }
            state = SlotStatus.Error("offline ASR model files missing: $reason", "ASR_MODEL_MISSING")
            error("offline ASR model files missing: $reason")
        }
        onStatus("Loading $displayName")
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0.0f),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = file("encoder").absolutePath,
                    decoder = file("decoder").absolutePath,
                    joiner = file("joiner").absolutePath
                ),
                tokens = file("tokens").absolutePath,
                numThreads = numThreads,
                debug = false,
                provider = provider,
                modelType = modelType,
                // sherpa 2.0.0 validates bpe_vocab as a path when modeling_unit=bpe; NeMo transducer packs
                // carry no bpe.vocab, so the unit must stay empty or the native config is rejected
                // (found on the OnePlus CPH2663, 2026-11-01).
                modelingUnit = if (bpeVocab == null) "" else modelingUnit,
                bpeVocab = bpeVocab?.absolutePath.orEmpty()
            ),
            decodingMethod = decodingMethod
        )
        try {
            recognizer = OfflineRecognizer(null, config)
            state = SlotStatus.Ready
            onProgress(1.0)
        } catch (error: Exception) {
            state = SlotStatus.Error(
                "offline ASR failed to load: ${error.message ?: error::class.simpleName}",
                "ASR_LOAD_FAILED"
            )
            throw error
        }
    }

    override suspend fun transcribe(
        samples: FloatArray,
        previousContext: String?,
        options: AsrOptions
    ): String {
        if (samples.isEmpty()) return ""
        val active = loaded()
        val stream = active.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            active.decode(stream)
            active.getResult(stream).text
        } finally {
            stream.release()
        }
    }

    /**
     * Decode the whole stream once and keep the model's own token times (ADR-0031). The final pass calls this
     * instead of [transcribe] per span; the sentence segmenter reads the resulting word times. Sherpa can
     * expose SentencePiece boundaries as literal ASCII spaces. Model-supplied clocks still need to pass
     * the caller's raw-text and sample-range checks before they can describe a meeting turn.
     */
    override suspend fun transcribeTimed(samples: FloatArray, options: AsrOptions): TimedTranscription {
        if (samples.isEmpty()) return TimedTranscription("", emptyList())
        val active = loaded()
        val stream = active.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            active.decode(stream)
            val result = active.getResult(stream)
            TimedTranscription.fromObservations(
                text = result.text,
                observations = TokenWords.observeTokens(result.tokens, result.timestamps, result.durations),
                language = result.lang.ifBlank { null }
            )
        } finally {
            stream.release()
        }
    }

    override fun close() {
        recognizer?.release()
        recognizer = null
        state = SlotStatus.Error("offline ASR is closed", "ASR_CLOSED")
    }

    private fun file(key: String): File = requireNotNull(files[key]) { "missing $key" }

    private fun loaded(): OfflineRecognizer =
        recognizer ?: error("offline ASR is not prepared")

    private fun initialStatus(): SlotStatus {
        val missing = REQUIRED_FILES.mapNotNull { key -> files[key]?.takeUnless { it.isFile }?.let { key } }
        return if (missing.isEmpty()) {
            SlotStatus.Error("offline ASR is present but not loaded", "ASR_NOT_PREPARED")
        } else {
            SlotStatus.Error(
                "offline ASR model files missing: ${missing.joinToString()}",
                "ASR_MODEL_MISSING"
            )
        }
    }

    companion object {
        const val SAMPLE_RATE = VadSegmenter.SAMPLE_RATE_HZ
        val REQUIRED_FILES = listOf("encoder", "decoder", "joiner", "tokens")

        fun fromPaths(
            encoder: File,
            decoder: File,
            joiner: File,
            tokens: File,
            displayName: String = "sherpa-onnx offline transducer",
            modelType: String = "nemo_transducer",
            numThreads: Int = 2,
            decodingMethod: String = "greedy_search",
            bpeVocab: File? = null
        ): SherpaOfflineAsr = SherpaOfflineAsr(
            files = mapOf(
                "encoder" to encoder,
                "decoder" to decoder,
                "joiner" to joiner,
                "tokens" to tokens
            ),
            displayName = displayName,
            modelType = modelType,
            numThreads = numThreads,
            decodingMethod = decodingMethod,
            bpeVocab = bpeVocab
        )
    }
}
