package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.asr.VadSlot
import java.io.File

/**
 * Silero VAD through the vendored sherpa-onnx runtime (ADR-0011).
 *
 * Silero decides only "is this 256 ms chunk speech". The boundaries, preroll, minimum and forced-final rules
 * live in [VadSegmenter], so the same state machine is unit-tested without a model and the final pass can
 * reuse the exact spans.
 *
 * The internal sherpa VAD segmenter also produces `SpeechSegment` objects; they are drained and discarded
 * after every chunk because this adapter's contract is the per-chunk decision, and leaving them queued would
 * grow unbounded over a two-hour session.
 *
 * Runs on the single capture worker that owns the stream. Not thread-safe.
 */
class SileroVad(
    private val model: File,
    private val threshold: Float = 0.5f,
    private val minSilenceSeconds: Float = 0.25f,
    private val minSpeechSeconds: Float = 0.1f,
    private val maxSpeechSeconds: Float = 12f,
    private val numThreads: Int = 1,
    override val displayName: String = "Silero VAD (sherpa-onnx)"
) : VadSlot {

    @Volatile
    private var vad: Vad? = null

    @Volatile
    private var state: SlotStatus = if (model.isFile) {
        SlotStatus.Error("Silero VAD is present but not loaded", "VAD_NOT_PREPARED")
    } else {
        SlotStatus.Error("Silero VAD model missing: ${model.absolutePath}", "VAD_MODEL_MISSING")
    }

    override fun status(): SlotStatus = state

    /**
     * A second native VAD instance over the same small model file. ME and THEM need independent Silero state;
     * duplicating the 2.2 MB weights is the documented trade-off, not sharing one stateful instance.
     */
    fun fork(displayName: String = this.displayName): SileroVad = SileroVad(
        model = model,
        threshold = threshold,
        minSilenceSeconds = minSilenceSeconds,
        minSpeechSeconds = minSpeechSeconds,
        maxSpeechSeconds = maxSpeechSeconds,
        numThreads = numThreads,
        displayName = displayName
    )

    // Native loaders throw a mix of exceptions; every failure must become a named SlotStatus.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        if (!model.isFile) {
            val reason = "Silero VAD model missing: ${model.absolutePath}"
            state = SlotStatus.Error(reason, "VAD_MODEL_MISSING")
            error(reason)
        }
        onStatus("Loading Silero VAD")
        val config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = model.absolutePath,
                threshold = threshold,
                minSilenceDuration = minSilenceSeconds,
                minSpeechDuration = minSpeechSeconds,
                windowSize = WINDOW_SIZE,
                maxSpeechDuration = maxSpeechSeconds
            ),
            sampleRate = VadSegmenter.SAMPLE_RATE_HZ,
            numThreads = numThreads,
            provider = "cpu",
            debug = false
        )
        try {
            vad = Vad(null, config)
            state = SlotStatus.Ready
            onProgress(1.0)
        } catch (error: Exception) {
            state = SlotStatus.Error(
                "Silero VAD failed to load: ${error.message ?: error::class.simpleName}",
                "VAD_LOAD_FAILED"
            )
            throw error
        }
    }

    override fun isSpeech(chunk: FloatArray): Boolean {
        require(chunk.size == VadSegmenter.CHUNK_SAMPLES) {
            "Silero VAD expects ${VadSegmenter.CHUNK_SAMPLES} samples, got ${chunk.size}"
        }
        val active = vad ?: error("Silero VAD is not prepared")
        active.acceptWaveform(chunk)
        val speech = active.isSpeechDetected()
        while (!active.empty()) active.pop()
        return speech
    }

    override fun reset() {
        vad?.reset()
        vad?.clear()
    }

    override fun close() {
        vad?.release()
        vad = null
        state = SlotStatus.Error("Silero VAD is closed", "VAD_CLOSED")
    }

    companion object {
        /** Catalogue VAD pack key from [com.kiku.pipeline.model.ModelPack.files]. */
        const val PACK_KEY = "silero_vad.onnx"

        fun fromPack(
            files: Map<String, File>,
            displayName: String = "Silero VAD (sherpa-onnx)"
        ): SileroVad = SileroVad(
            model = requireNotNull(files[PACK_KEY]) { "VAD pack is missing $PACK_KEY" },
            displayName = displayName
        )

        /** Silero's native window is 512 samples; the caller still feeds 4096-sample VAD chunks. */
        private const val WINDOW_SIZE = 512
    }
}
