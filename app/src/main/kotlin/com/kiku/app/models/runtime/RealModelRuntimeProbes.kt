package com.kiku.app.models.runtime

import com.kiku.pipeline.model.ModelPackLease
import java.io.File

/** Production dispatch. Only families with a real constructor are handled; the checker rejects the rest. */
internal class RealModelRuntimeProbes : ModelRuntimeProbes {

    override suspend fun open(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe =
        when (ModelRuntimePlan.of(lease.pack).family) {
            ModelRuntimeFamily.LLAMA_NOTES -> openNotesProbe(lease)
            ModelRuntimeFamily.LITERT_LM_NOTES -> openLiteRtLmNotesProbe(lease)
            ModelRuntimeFamily.LLAMA_EMBEDDING -> openEmbeddingProbe(lease)
            ModelRuntimeFamily.STREAMING_CTC_ASR,
            ModelRuntimeFamily.STREAMING_TRANSDUCER_ASR,
            ModelRuntimeFamily.OFFLINE_TRANSDUCER_ASR -> openAsrProbe(lease, speechFixture)

            ModelRuntimeFamily.MOONSHINE_STREAMING_ASR -> openMoonshineProbe(lease, speechFixture)
            ModelRuntimeFamily.LITERT_LM_ASR -> openQwenAsrProbe(lease, speechFixture)
            ModelRuntimeFamily.SILERO_VAD -> openVadProbe(lease, speechFixture)
            ModelRuntimeFamily.LITERT_DIARIZATION -> openDiarizationProbe(lease, speechFixture)
            ModelRuntimeFamily.LITERT_SPEAKER_EMBEDDING -> openSpeakerProbe(lease, speechFixture)
            ModelRuntimeFamily.ONNX_SPEAKER_EMBEDDING -> openOnnxSpeakerProbe(lease, speechFixture)
            ModelRuntimeFamily.ONNX_STREAMING_CTC_ASR -> openOnnxAsrProbe(lease, speechFixture)
            ModelRuntimeFamily.UNSUPPORTED -> throw ModelRuntimeProbeException(
                ModelRuntimeCheckPhase.CONFIG,
                "RUNTIME_FAMILY_UNSUPPORTED",
                lease.pack.runtime.name
            )
        }

    private fun openQwenAsrProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe =
        object : ModelRuntimeProbe {
            override suspend fun run(): ModelRuntimeProbeResult {
                if (speechFixture == null) return ModelRuntimeProbeResult.LoadedOnly
                val bundle = lease.files.values.firstOrNull { it.name.endsWith(".litertlm") }
                    ?: throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.CONFIG, "NO_LITERTLM")
                val characters = try {
                    val type = Class.forName("com.kiku.ml.litertlm.LiteRtLmAsr")
                    val slot = type.getConstructor(File::class.java).newInstance(bundle)
                        as com.kiku.pipeline.asr.AsrSlot
                    try {
                        slot.prepare({}, {})
                        val wav = readWav(speechFixture)
                        slot.transcribe(wav, null).length
                    } finally {
                        slot.close()
                    }
                } catch (missing: ClassNotFoundException) {
                    throw ModelRuntimeProbeException(
                        ModelRuntimeCheckPhase.CONFIG,
                        "LITERTLM_RUNTIME_NOT_IN_BUILD",
                        "build with -Pkiku.litertlm=true"
                    )
                }
                if (characters <= 0) {
                    throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.INFERENCE, "QWEN_ASR_NO_TEXT")
                }
                return ModelRuntimeProbeResult.SpeechTranscribed(characters)
            }

            override fun close() = Unit
        }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var cursor = 12
        while (cursor + 8 <= bytes.size) {
            val id = String(bytes, cursor, 4, Charsets.US_ASCII)
            val size = buffer.getInt(cursor + 4)
            if (id == "data") {
                val offset = cursor + 8
                return FloatArray(size / 2) { index -> buffer.getShort(offset + index * 2) / 32_768f }
            }
            cursor += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    private fun openMoonshineProbe(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe =
        object : ModelRuntimeProbe {
            override suspend fun run(): ModelRuntimeProbeResult {
                if (speechFixture == null) return ModelRuntimeProbeResult.LoadedOnly
                val directory = lease.files.values.firstOrNull()?.parentFile
                    ?: throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.CONFIG, "NO_FILES")
                val characters = try {
                    val probe = Class.forName("com.kiku.ml.moonshine.MoonshineProbe")
                    probe.getMethod("run", File::class.java, File::class.java)
                        .invoke(null, directory, speechFixture) as Int
                } catch (missing: ClassNotFoundException) {
                    throw ModelRuntimeProbeException(
                        ModelRuntimeCheckPhase.CONFIG,
                        "MOONSHINE_RUNTIME_NOT_IN_BUILD",
                        "build with -Pkiku.moonshine=true"
                    )
                }
                if (characters <= 0) {
                    throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.INFERENCE, "MOONSHINE_NO_TEXT")
                }
                return ModelRuntimeProbeResult.SpeechTranscribed(characters)
            }

            override fun close() = Unit
        }
}
