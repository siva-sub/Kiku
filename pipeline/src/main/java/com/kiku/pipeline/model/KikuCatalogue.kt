package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.SlotName

/**
 * A catalogue pack with the two facts that do not belong on [ModelPack] itself: whether it is the
 * default for its slot, and how its resident figure was obtained.
 *
 * [residentBasis] is deliberately explicit. A weights-only sum is a lower bound, not a phone RSS
 * measurement, and the picker must not present it as one (ADR-0005, CODING_STANDARDS rule 6).
 */
data class CataloguePack(
    val pack: ModelPack,
    val defaultForSlot: Boolean,
    val residentBasis: String
)

/**
 * The curated catalogue: every file is pinned to a revision and verified by the digest Hugging Face
 * publishes for it (the LFS oid is the file's SHA-256).
 *
 * Pins were read from the Hugging Face registry on 2026-10-25 and are recorded, with exact sizes and
 * digests, in `catalogue/models.json` and `docs/research/model-catalogue-pins.md`. A pack is the unit
 * a runtime needs; a deliverable remains one model at one quantization (ADR-0005).
 *
 * Slot defaults, deliberately: the live pass is the CC-BY fast-conformer CTC; the final pass is the
 * supported Parakeet v3 int8, not the unvalidated Ultra export (ADR-0012 ledger); notes are Qwen3.5
 * 0.8B Q4_K_M; embeddings are EmbeddingGemma 2 Q8_0; VAD is Silero; diarization is WeSpeaker plus
 * pyannote. Nemotron 3.5 and Parakeet Ultra are present, Experimental, and not default.
 */
object KikuCatalogue {
    const val REGIONAL_FINAL = "final-scicom-v6-int8"
    const val VERIFIED_FINAL = "final-scicom-v6-ambernet"
    val regionalFinalIds = setOf(REGIONAL_FINAL, VERIFIED_FINAL)

    private val asr = CatalogueAsrDeliverables
    private val local = CatalogueLocalDeliverables

    val packs: List<CataloguePack> = listOf(
        CataloguePack(
            pack(
                "live-fastconformer-ctc-en-80ms-int8", "Live ASR — FastConformer CTC", SlotName.LIVE_ASR,
                ModelRuntime.SHERPA_STREAMING_CTC,
                asr.liveCtcModel to "model.int8.onnx", asr.liveCtcTokens to "tokens.txt",
                description = "Streaming cache-aware CTC; the live pass only."
            ),
            true, "Exact installed weights bytes (lower bound); no phone peak-RSS measurement in this change."
        ),
        CatalogueSpecialists.live,
        CatalogueSpecialists.regionalFinal,
        CatalogueSpecialists.verifiedFinal,
        CatalogueSpecialists.speaker,
        CataloguePack(
            pack(
                "final-polyglot-lion-0.6b", "Final ASR — Polyglot-Lion 0.6B (LiteRT-LM)",
                SlotName.FINAL_ASR, ModelRuntime.LITERT_LM_ASR,
                CatalogueAsrDeliverables.polyglotLion06b to "model.litertlm",
                experimental = true,
                description = "Singapore English/Singlish, Mandarin, Tamil and Malay; MIT; final pass only."
            ),
            false, "Exact installed weights bytes (lower bound); phone benchmark pending."
        ),
        CataloguePack(
            pack(
                "final-qwen3-asr-0.6b", "Final ASR — Qwen3-ASR 0.6B (LiteRT-LM)",
                SlotName.FINAL_ASR, ModelRuntime.LITERT_LM_ASR,
                CatalogueAsrDeliverables.qwen3Asr06b to "qwen3_asr_0.6b_5s_i8.litertlm",
                description = "LiteRT-LM audio-in bundle; five-second windows, final pass only."
            ),
            false, "Exact installed weights bytes (lower bound); phone benchmark pending."
        ),
        CataloguePack(
            pack(
                "live-moonshine-medium", "Live ASR — Moonshine Medium + diarization", SlotName.LIVE_ASR,
                ModelRuntime.MOONSHINE_STREAMING,
                CatalogueMoonshineDeliverables.encoderOrt to "encoder.ort",
                CatalogueMoonshineDeliverables.adapterOrt to "adapter.ort",
                CatalogueMoonshineDeliverables.crossKvOrt to "cross_kv.ort",
                CatalogueMoonshineDeliverables.decoderKvOrt to "decoder_kv.ort",
                CatalogueMoonshineDeliverables.frontendModelOrt to "frontend.model.ort",
                CatalogueMoonshineDeliverables.frontendWeightsOrt to "frontend.weights.ort",
                CatalogueMoonshineDeliverables.streamingConfig to "streaming_config.json",
                CatalogueMoonshineDeliverables.tokenizer to "tokenizer.bin",
                CatalogueMoonshineDeliverables.segmentation to "segmentation.ort",
                CatalogueMoonshineDeliverables.embedding to "embedding.ort",
                description = "English streaming ASR with built-in streaming VBx diarization; MIT weights + CC-BY-4.0 diarization models."
            ),
            false, "269,141,623 installed bytes (lower bound); phone RTF measured with diarization."
        ),
        CataloguePack(
            pack(
                "live-nemotron-3.5-asr-streaming-0.6b-int8", "Live ASR — Nemotron 3.5 (Experimental)",
                SlotName.LIVE_ASR, ModelRuntime.SHERPA_STREAMING_TRANSDUCER,
                asr.nemotronEncoder to "encoder.int8.onnx", asr.nemotronDecoder to "decoder.int8.onnx",
                asr.nemotronJoiner to "joiner.int8.onnx", asr.nemotronTokens to "tokens.txt",
                experimental = true,
                description = "OpenMDW-1.1; not default until licence review and a reference-phone run."
            ),
            false, "Exact installed weights bytes (lower bound); no phone peak-RSS measurement in this change."
        ),
        CataloguePack(
            pack(
                "final-parakeet-tdt-0.6b-v3-int8", "Final ASR — Parakeet TDT v3", SlotName.FINAL_ASR,
                ModelRuntime.SHERPA_OFFLINE_TRANSDUCER,
                asr.v3Encoder to "encoder.int8.onnx", asr.v3Decoder to "decoder.int8.onnx",
                asr.v3Joiner to "joiner.int8.onnx", asr.v3Tokens to "tokens.txt",
                description = "Supported accuracy-tier final pass."
            ),
            true, "Exact installed weights bytes (lower bound); no phone peak-RSS measurement in this change."
        ),
        CataloguePack(
            pack(
                "final-parakeet-ultra-int8", "Final ASR — Parakeet Ultra (Experimental)", SlotName.FINAL_ASR,
                ModelRuntime.SHERPA_OFFLINE_TRANSDUCER,
                asr.ultraEncoder to "encoder.int8.onnx", asr.ultraDecoder to "decoder.int8.onnx",
                asr.ultraJoiner to "joiner.int8.onnx", asr.ultraTokens to "tokens.txt",
                experimental = true,
                description = "Community int8 export; not promoted until it has run on the reference phone."
            ),
            false, "Exact installed weights bytes (lower bound); no phone peak-RSS measurement in this change."
        ),
        CataloguePack(
            pack(
                "diarization-wespeaker-pyannote", "Diarization — WeSpeaker + pyannote", SlotName.DIARIZATION,
                ModelRuntime.LITERT_WESPEAKER,
                local.wespeaker to "wespeaker-resnet34.tflite", local.pyannote to "pyannote-segmentation.tflite",
                description = "Offline LiteRT segmentation and embedding; real-audio inference verified on " +
                    "API 36 x86_64."
            ),
            true, "33,878,336 installed weights bytes (lower bound); emulator inference, not reference-phone RSS."
        ),
        CataloguePack(
            pack(
                "speaker-embedding-wespeaker", "Speaker embedding — WeSpeaker", SlotName.SPEAKER_EMBEDDING,
                ModelRuntime.LITERT_WESPEAKER, local.wespeaker to "wespeaker-resnet34.tflite",
                description = "Voiceprint embeddings; shares the diarization deliverable, no second copy."
            ),
            true, "Exact installed weights bytes (lower bound); no phone peak-RSS measurement in this change."
        ),
        CataloguePack(
            pack(
                "vad-silero-v5", "VAD — Silero v5", SlotName.VAD, ModelRuntime.SILERO_VAD,
                local.silero to "silero_vad.onnx"
            ),
            true, "Exact installed weights bytes; the runtime adds a small fixed state buffer."
        ),
        CataloguePack(
            pack(
                "notes-qwen3.5-0.8b-q4", "Notes — Qwen3.5 0.8B Q4_K_M", SlotName.NOTES,
                ModelRuntime.LLAMA_GGUF, local.qwen to "Qwen3.5-0.8B-Q4_K_M.gguf"
            ),
            true, "Arm Ltd's measured 1,109 MB peak on a vivo X300, Android 16; the only measured resident figure here."
        ),
        CataloguePack(
            pack(
                "notes-gemma4-e2b-live-tidy", "Notes — Gemma 4 E2B + live/tidy LoRAs (English)",
                com.kiku.core.SlotName.NOTES, ModelRuntime.LLAMA_GGUF,
                local.gemma4E2bBase to "gemma-4-E2B-it-Q4_K_M.gguf",
                local.gemma4NotesLora to "minutes-notes-lora-v3.gguf",
                local.gemma4TidyLora to "minutes-tidy-lora.gguf",
                experimental = true,
                description = "One base model, live-notes and tidy-notes adapters; English; 30 s live windows."
            ),
            false, "Approximate: 3.1 GB base + 0.1 GB adapters + llama.cpp KV/state; not yet measured on this phone."
        ),
        CataloguePack(
            pack(
                "notes-lfm3-1.7b-int4", "Notes — LFM3-1.7B (best quality, slower)",
                SlotName.NOTES, ModelRuntime.LITERT_LM_TEXT,
                local.lfm3Notes to "LFM3-1.7B_mixed_int4_ekv4096.litertlm",
                experimental = true,
                description = "Concise notes from short excerpts only: empty or overflowed once the transcript " +
                    "reached about 1,200 words in phone tests. Requires the opt-in LiteRT-LM runtime."
            ),
            false, "Rough peak RSS from the model card (CPU int4, about 2.2 GB); not measured on this phone."
        ),
        CataloguePack(
            pack(
                "live-asr-futo-asr4all-stream-c16r4", "Live ASR — FUTO asr4all streaming CTC",
                SlotName.LIVE_ASR, ModelRuntime.ONNX_STREAMING_CTC,
                local.futoStreamGraph to "stream_c16r4.onnx",
                local.futoWeights to "asr4all.onnx.data",
                local.futoStreamMetadata to "metadata.json",
                experimental = true,
                description = "Cache-aware 1.72 s-window CTC for the live path; requires -Pkiku.futo=true."
            ),
            false, "Exact installed bytes (lower bound); host streaming run measured, phone RSS was not."
        ),
        CataloguePack(
            pack(
                "speaker-embedding-futo-asr4all-sv", "Speaker voiceprint — FUTO asr4all sv",
                SlotName.SPEAKER_EMBEDDING, ModelRuntime.ONNX_SPEAKER_EMBEDDING,
                local.futoSvGraph to "sv.onnx", local.futoWeights to "asr4all.onnx.data",
                experimental = true,
                description = "512-d voice embedding from a fixed 3 s window; requires the ONNX Runtime " +
                    "optional build (-Pkiku.futo=true)."
            ),
            false, "Exact installed bytes (lower bound); the 3 s window and JVM inference were run, phone " +
                "RSS was not measured."
        ),
        CataloguePack(
            pack(
                "dictation-speakoflow-mini-0.8b-q4", "Cleanup — SpeakoFlow Mini 0.8B Q4_K_M", SlotName.DICTATION,
                ModelRuntime.LLAMA_GGUF, local.speakoflow to "SpeakoFlow-Mini-0.8B-Q4_K_M.gguf",
                description = "Applies the correction the speaker made and otherwise leaves the text alone; " +
                    "not a punctuator or a summariser (ADR-0031)."
            ),
            true, "Same Qwen3.5-0.8B family and quantisation as the notes pack; the 1,109 MB resident figure is " +
                "borrowed from the measured notes peak, not independently measured."
        ),
        CataloguePack(
            pack(
                "embedding-embeddinggemma-2-q8", "Embeddings — EmbeddingGemma 2 Q8_0", SlotName.EMBEDDING,
                ModelRuntime.LLAMA_GGUF, local.embeddingGemma to "embeddinggemma-2-Q8_0.gguf",
                description = "Text only; its absence is the supported BM25-only mode (ADR-0009/0013)."
            ),
            true, "Exact installed weights bytes (lower bound); no phone peak-RSS measurement in this change."
        )
    )

    fun pack(id: String): ModelPack? = packs.firstOrNull { it.pack.id == id }?.pack

    fun forSlot(slot: SlotName): List<ModelPack> = packs.filter { it.pack.slot == slot }.map { it.pack }

    /** The one pack a slot uses when nothing else is selected. `null` is a valid answer (ADR-0020). */
    fun defaultFor(slot: SlotName): ModelPack? =
        packs.firstOrNull { it.pack.slot == slot && it.defaultForSlot }?.pack

    private fun pack(
        id: String,
        displayName: String,
        slot: SlotName,
        runtime: ModelRuntime,
        vararg artifacts: Pair<Deliverable, String>,
        experimental: Boolean = false,
        description: String = ""
    ) = ModelPack(
        id = id,
        displayName = displayName,
        slot = slot,
        runtime = runtime,
        artifacts = artifacts.map { (deliverable, name) -> ModelArtifact(name, deliverable) },
        experimental = experimental,
        description = description
    )
}
