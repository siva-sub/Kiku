package com.kiku.app.models.runtime

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelRuntime

/** What a family can prove without a speech fixture. */
internal enum class ModelRuntimeInference {
    NONE,
    NOTES,
    EMBEDDING,
    SPEECH_FIXTURE
}

/**
 * The production plan for one pack: its family, whether a checker exists, and what can be inferred.
 *
 * This is deliberately a plan, not a claim. A pack with no production constructor is unsupported and can only
 * reach [ModelRuntimeHealth.FILES_VERIFIED].
 */
internal data class ModelRuntimePlan(
    val family: ModelRuntimeFamily,
    val loadSupported: Boolean,
    val inference: ModelRuntimeInference
) {
    /** A result kind belongs to this family; a probe cannot claim notes from an ASR slot, for example. */
    fun accepts(result: ModelRuntimeProbeResult): Boolean = when (family) {
        ModelRuntimeFamily.LLAMA_NOTES,
        ModelRuntimeFamily.LITERT_LM_NOTES -> result is ModelRuntimeProbeResult.NotesGenerated
        ModelRuntimeFamily.LLAMA_EMBEDDING -> result is ModelRuntimeProbeResult.EmbeddingValidated
        ModelRuntimeFamily.STREAMING_CTC_ASR,
        ModelRuntimeFamily.STREAMING_TRANSDUCER_ASR,
        ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR,
        ModelRuntimeFamily.ONNX_STREAMING_CTC_ASR,
        ModelRuntimeFamily.MOONSHINE_STREAMING_ASR,
        ModelRuntimeFamily.LITERT_LM_ASR ->
            result is ModelRuntimeProbeResult.SpeechTranscribed || result is ModelRuntimeProbeResult.LoadedOnly

        ModelRuntimeFamily.SILERO_VAD ->
            result is ModelRuntimeProbeResult.VadDetected || result is ModelRuntimeProbeResult.LoadedOnly

        ModelRuntimeFamily.LITERT_DIARIZATION ->
            result is ModelRuntimeProbeResult.DiarizationLabelled || result is ModelRuntimeProbeResult.LoadedOnly

        ModelRuntimeFamily.LITERT_SPEAKER_EMBEDDING,
        ModelRuntimeFamily.ONNX_SPEAKER_EMBEDDING ->
            result is ModelRuntimeProbeResult.SpeakerEmbedded || result is ModelRuntimeProbeResult.LoadedOnly

        ModelRuntimeFamily.UNSUPPORTED -> false
    }

    companion object {
        fun of(pack: ModelPack): ModelRuntimePlan = when (pack.runtime) {
            ModelRuntime.SHERPA_STREAMING_CTC -> supported(
                ModelRuntimeFamily.STREAMING_CTC_ASR, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.SHERPA_ROUTED_TRANSDUCER, ModelRuntime.SHERPA_STREAMING_TRANSDUCER -> supported(
                ModelRuntimeFamily.STREAMING_TRANSDUCER_ASR, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.SHERPA_OFFLINE_TRANSDUCER -> supported(
                ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.SILERO_VAD -> supported(
                ModelRuntimeFamily.SILERO_VAD, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.LITERT_WESPEAKER -> wespeakerPlan(pack)

            ModelRuntime.LLAMA_GGUF -> llamaPlan(pack)

            ModelRuntime.SHERPA_SPEAKER_EMBEDDING, ModelRuntime.ONNX_SPEAKER_EMBEDDING -> supported(
                ModelRuntimeFamily.ONNX_SPEAKER_EMBEDDING, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.ONNX_STREAMING_CTC -> supported(
                ModelRuntimeFamily.ONNX_STREAMING_CTC_ASR, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.MOONSHINE_STREAMING -> supported(
                ModelRuntimeFamily.MOONSHINE_STREAMING_ASR, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.LITERT_LM_ASR -> supported(
                ModelRuntimeFamily.LITERT_LM_ASR, ModelRuntimeInference.SPEECH_FIXTURE
            )

            ModelRuntime.LITERT_LM_TEXT -> supported(
                ModelRuntimeFamily.LITERT_LM_NOTES, ModelRuntimeInference.NOTES
            )

            ModelRuntime.PYANNOTE_SEGMENTATION, ModelRuntime.LITERT_EMBEDDING -> unsupported()
        }

        private fun llamaPlan(pack: ModelPack): ModelRuntimePlan = when (pack.slot) {
            SlotName.NOTES, SlotName.DICTATION ->
                supported(ModelRuntimeFamily.LLAMA_NOTES, ModelRuntimeInference.NOTES)
            SlotName.EMBEDDING -> supported(ModelRuntimeFamily.LLAMA_EMBEDDING, ModelRuntimeInference.EMBEDDING)
            else -> unsupported()
        }

        private fun wespeakerPlan(pack: ModelPack): ModelRuntimePlan = when (pack.slot) {
            SlotName.DIARIZATION -> supported(
                ModelRuntimeFamily.LITERT_DIARIZATION, ModelRuntimeInference.SPEECH_FIXTURE
            )
            SlotName.SPEAKER_EMBEDDING -> supported(
                ModelRuntimeFamily.LITERT_SPEAKER_EMBEDDING, ModelRuntimeInference.SPEECH_FIXTURE
            )
            else -> unsupported()
        }

        private fun supported(family: ModelRuntimeFamily, inference: ModelRuntimeInference) =
            ModelRuntimePlan(family, loadSupported = true, inference = inference)

        private fun unsupported() = ModelRuntimePlan(
            ModelRuntimeFamily.UNSUPPORTED,
            loadSupported = false,
            inference = ModelRuntimeInference.NONE
        )
    }
}
