package com.kiku.app.models.runtime

import com.kiku.core.SlotName
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Planning names every catalogue family and never invents support for an unrepresented runtime. */
class ModelRuntimePlanTest {

    @Test
    fun `every catalogue pack maps to a supported family`() {
        val expected = mapOf(
            "live-voxnexus-en-zh-int8" to ModelRuntimeFamily.STREAMING_TRANSDUCER_ASR,
            "final-scicom-v6-int8" to ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR,
            "final-scicom-v6-ambernet" to ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR,
            "speaker-campplus-zh-en" to ModelRuntimeFamily.ONNX_SPEAKER_EMBEDDING,
            "live-fastconformer-ctc-en-80ms-int8" to ModelRuntimeFamily.STREAMING_CTC_ASR,
            "live-moonshine-medium" to ModelRuntimeFamily.MOONSHINE_STREAMING_ASR,
            "final-qwen3-asr-0.6b" to ModelRuntimeFamily.LITERT_LM_ASR,
            "final-polyglot-lion-0.6b" to ModelRuntimeFamily.LITERT_LM_ASR,
            "notes-gemma4-e2b-live-tidy" to ModelRuntimeFamily.LLAMA_NOTES,
            "live-nemotron-3.5-asr-streaming-0.6b-int8" to ModelRuntimeFamily.STREAMING_TRANSDUCER_ASR,
            "final-parakeet-tdt-0.6b-v3-int8" to ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR,
            "final-parakeet-ultra-int8" to ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR,
            "diarization-wespeaker-pyannote" to ModelRuntimeFamily.LITERT_DIARIZATION,
            "speaker-embedding-wespeaker" to ModelRuntimeFamily.LITERT_SPEAKER_EMBEDDING,
            "vad-silero-v5" to ModelRuntimeFamily.SILERO_VAD,
            "notes-qwen3.5-0.8b-q4" to ModelRuntimeFamily.LLAMA_NOTES,
            "embedding-embeddinggemma-2-q8" to ModelRuntimeFamily.LLAMA_EMBEDDING,
            "dictation-speakoflow-mini-0.8b-q4" to ModelRuntimeFamily.LLAMA_NOTES,
            "speaker-embedding-futo-asr4all-sv" to ModelRuntimeFamily.ONNX_SPEAKER_EMBEDDING,
            "live-asr-futo-asr4all-stream-c16r4" to ModelRuntimeFamily.ONNX_STREAMING_CTC_ASR,
            "notes-lfm3-1.7b-int4" to ModelRuntimeFamily.LITERT_LM_NOTES
        )

        KikuCatalogue.packs.forEach { catalogue ->
            val plan = ModelRuntimePlan.of(catalogue.pack)
            assertEquals(catalogue.pack.id, expected.getValue(catalogue.pack.id), plan.family)
            assertTrue("${catalogue.pack.id} must have a production checker", plan.loadSupported)
        }
    }

    @Test
    fun `inference plan distinguishes text from speech families`() {
        val notes = ModelRuntimePlan.of(RuntimeCheckFixtures.pack(slot = SlotName.NOTES))
        val embedding = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(slot = SlotName.EMBEDDING, artifactName = "embedding.gguf")
        )
        val asr = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(
                slot = SlotName.LIVE_ASR,
                runtime = ModelRuntime.SHERPA_STREAMING_CTC,
                artifactName = "model.onnx"
            )
        )
        val vad = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(
                slot = SlotName.VAD,
                runtime = ModelRuntime.SILERO_VAD,
                artifactName = "silero.onnx"
            )
        )

        assertEquals(ModelRuntimeInference.NOTES, notes.inference)
        assertEquals(ModelRuntimeInference.EMBEDDING, embedding.inference)
        assertEquals(ModelRuntimeInference.SPEECH_FIXTURE, asr.inference)
        assertEquals(ModelRuntimeInference.SPEECH_FIXTURE, vad.inference)
    }

    @Test
    fun `litet wespeaker is family specific`() {
        val diarization = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(
                slot = SlotName.DIARIZATION,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            )
        )
        val speaker = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(
                slot = SlotName.SPEAKER_EMBEDDING,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            )
        )
        val wrongSlot = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(
                slot = SlotName.VAD,
                runtime = ModelRuntime.LITERT_WESPEAKER,
                artifactName = "wespeaker.tflite"
            )
        )

        assertEquals(ModelRuntimeFamily.LITERT_DIARIZATION, diarization.family)
        assertEquals(ModelRuntimeFamily.LITERT_SPEAKER_EMBEDDING, speaker.family)
        assertEquals(ModelRuntimeFamily.UNSUPPORTED, wrongSlot.family)
        assertFalse(wrongSlot.loadSupported)
    }

    @Test
    fun `llama gguf outside the text slots is unsupported`() {
        val plan = ModelRuntimePlan.of(
            RuntimeCheckFixtures.pack(slot = SlotName.VAD, runtime = ModelRuntime.LLAMA_GGUF)
        )
        assertEquals(ModelRuntimeFamily.UNSUPPORTED, plan.family)
        assertFalse(plan.loadSupported)
        assertEquals(ModelRuntimeInference.NONE, plan.inference)
    }

    @Test
    fun `runtimes without a production checker are named unsupported`() {
        listOf(ModelRuntime.PYANNOTE_SEGMENTATION, ModelRuntime.LITERT_EMBEDDING).forEach { runtime ->
            val plan = ModelRuntimePlan.of(
                RuntimeCheckFixtures.pack(slot = SlotName.EMBEDDING, runtime = runtime, artifactName = "model.bin")
            )
            assertEquals(runtime.name, ModelRuntimeFamily.UNSUPPORTED, plan.family)
            assertFalse(runtime.name, plan.loadSupported)
        }
    }
}
