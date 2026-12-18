package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.VadSegmenter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Accept only a complete pair of lease-verified files, never the regional or English vocabulary. */
internal fun senseVoiceOpener(files: Map<String, File>): (() -> AsrSlot)? {
    val graph = files["sensevoice.int8.onnx"]?.takeIf { it.isFile } ?: return null
    val tokens = files["sensevoice-tokens.txt"]?.takeIf { it.isFile } ?: return null
    return { SenseVoiceFinal(graph, tokens) }
}

/** A disagreement or leaked control token is an abstention; keep the previous recognizer’s words. */
internal fun senseVoiceText(language: String, text: String): String {
    if (language != "zh" && language != "<|zh|>") return ""
    if ("<|" in text || "|>" in text) return ""
    return text.trim()
}

/** One bounded VAD span at a time on the serial replay worker. No emotion or event metadata leaves it. */
internal class SenseVoiceFinal(private val graph: File, private val tokens: File) : AsrSlot {
    override val displayName = "SenseVoiceSmall Mandarin"
    override val capabilities = AsrCapabilities()
    private var recognizer: OfflineRecognizer? = null

    override fun status() = if (recognizer != null) SlotStatus.Ready else
        SlotStatus.Error("SenseVoice is not prepared", "ASR_NOT_PREPARED")

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        currentCoroutineContext().ensureActive()
        check(recognizer == null && graph.isFile && tokens.isFile)
        onStatus("Loading $displayName")
        // Match SenseVoicePhoneTest: auto gives us an independent veto, even on explicit imports.
        val model = OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(
                model = graph.absolutePath, language = "auto", useInverseTextNormalization = true
            ),
            tokens = tokens.absolutePath, numThreads = 1, provider = "cpu", debug = false, modelingUnit = ""
        )
        recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0f),
            modelConfig = model, decodingMethod = "greedy_search"
        ))
        currentCoroutineContext().ensureActive()
        onProgress(1.0)
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        currentCoroutineContext().ensureActive()
        if (samples.isEmpty()) return ""
        require(samples.size <= VadSegmenter.MAX_SEGMENT_SAMPLES && samples.all { it.isFinite() })
        val active = checkNotNull(recognizer)
        val stream = active.createStream()
        return try {
            stream.acceptWaveform(samples, 16000)
            active.decode(stream)
            currentCoroutineContext().ensureActive()
            val result = active.getResult(stream)
            senseVoiceText(result.lang, result.text)
        } finally {
            stream.release()
        }
    }

    override fun close() {
        val active = recognizer
        recognizer = null
        active?.release()
    }
}
