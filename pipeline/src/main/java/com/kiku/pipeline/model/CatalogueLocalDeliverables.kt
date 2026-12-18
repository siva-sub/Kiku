package com.kiku.pipeline.model

import com.kiku.core.Licence
import com.kiku.core.SlotName

/** VAD, diarization, notes and embedding files, pinned from the same 2026-10-25 registry read. */
internal object CatalogueLocalDeliverables {

    private const val PINS = CataloguePins.EVIDENCE

    val silero = CataloguePins.singleFile(
        id = "silero-vad-v5-onnx",
        displayName = "Silero VAD v5 ONNX",
        slot = SlotName.VAD,
        repo = "soniqo/Silero-VAD-v5-ONNX",
        revision = "23bcfdd8febd30b8da793514290f42f1a08c18e1",
        file = "silero-vad.onnx",
        sha256 = "a4a068cd6cf1ea8355b84327595838ca748ec29a25bc91fc82e6c299ccdc5808",
        bytes = 2_243_022,
        licence = Licence.MIT,
        credit = "Silero VAD v5 (MIT), ONNX export by soniqo.",
        evidence = "$PINS#silero-vad-v5"
    )

    // Both graphs ran on the API 36 x86_64 emulator with real four-speaker audio on 2026-10-25.
    // The older 18 MB ONNX-segmentation/FP16-LiteRT-embedding pair cannot feed this LiteRT runtime.
    val wespeaker = CataloguePins.singleFile(
        id = "wespeaker-resnet34-fp32-litert",
        displayName = "WeSpeaker ResNet34-LM FP32 LiteRT",
        slot = SlotName.SPEAKER_EMBEDDING,
        repo = "soniqo/WeSpeaker-ResNet34-LM-LiteRT",
        revision = "553304ecf067b6bf0af7c48e899aa78fec276e1f",
        file = "wespeaker-resnet34.tflite",
        sha256 = "7ac73bda7f3911a32406bb14ae4797a663c2029b2ed634fb58e1873d5be95d69",
        bytes = 26_612_976,
        licence = Licence.CC_BY_4,
        credit = "WeSpeaker ResNet34-LM weights (CC-BY-4.0); FP32 LiteRT export by soniqo.",
        evidence = "$PINS#diarization-wespeaker-pyannote"
    )

    val pyannote = CataloguePins.singleFile(
        id = "pyannote-segmentation-3.0-fp32-litert",
        displayName = "pyannote segmentation 3.0 FP32 LiteRT",
        slot = SlotName.DIARIZATION,
        repo = "soniqo/Pyannote-Segmentation-LiteRT",
        revision = "8422f41c2d87cafe24be03d731b64c74eab2c126",
        file = "pyannote-segmentation.tflite",
        sha256 = "0232d4098c5069d012b92cb4b5d8cf148807777aa214203e4706a282e640f259",
        bytes = 7_265_360,
        licence = Licence.MIT,
        credit = "pyannote segmentation 3.0 (MIT), streaming FP32 LiteRT export by soniqo.",
        evidence = "$PINS#diarization-wespeaker-pyannote"
    )

    val qwen = CataloguePins.singleFile(
        id = "qwen3.5-0.8b-q4-k-m-gguf",
        displayName = "Qwen3.5 0.8B Q4_K_M (llama.cpp)",
        slot = SlotName.NOTES,
        repo = "unsloth/Qwen3.5-0.8B-GGUF",
        revision = "6ab461498e2023f6e3c1baea90a8f0fe38ab64d0",
        file = "Qwen3.5-0.8B-Q4_K_M.gguf",
        sha256 = "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
        bytes = 532_517_120,
        licence = Licence.APACHE_2,
        credit = "Qwen3.5 0.8B by Qwen Team, Alibaba Cloud (Apache-2.0); GGUF Q4_K_M by Unsloth.",
        evidence = "$PINS#notes-qwen3.5-0.8b-q4-k-m",
        residentBytes = 1_109_000_000
    )

    val futoWeights = CataloguePins.singleFile(
        id = "futo-asr4all-weights",
        displayName = "FUTO asr4all shared weights (ONNX external data)",
        slot = SlotName.LIVE_ASR,
        repo = "futo-org/asr4all-l-plus",
        revision = "229adef94973de1ee8d7ff8becec3278479cd4d3",
        file = "onnx/asr4all.onnx.data",
        sha256 = "6244044d75815baa5103014176f4d6126a5fdead9908c978fad0ef659e622841",
        bytes = 400_193_664,
        licence = Licence.APACHE_2,
        credit = "FUTO asr4all-l-plus shared encoder weights (FUTO Ethical Use 1.0; graph and heads by FUTO).",
        evidence = "$PINS#futo-asr4all-shared-weights",
        residentBytes = 400_193_664
    )

    val futoStreamGraph = CataloguePins.singleFile(
        id = "futo-asr4all-stream-c16r4-graph",
        displayName = "FUTO asr4all stream_c16r4 graph (ONNX)",
        slot = SlotName.LIVE_ASR,
        repo = "futo-org/asr4all-l-plus",
        revision = "229adef94973de1ee8d7ff8becec3278479cd4d3",
        file = "onnx/stream_c16r4.onnx",
        sha256 = "4ca24b8f075811929607f7ef49f1183b66aa7380b0823caaa6be6cea74888a3b",
        bytes = 558_194,
        licence = Licence.APACHE_2,
        credit = "FUTO asr4all-l-plus streaming CTC graph (FUTO Ethical Use 1.0; graph and heads by FUTO).",
        evidence = "$PINS#live-asr-futo-asr4all-stream-c16r4",
        residentBytes = 558_194
    )

    val futoStreamMetadata = CataloguePins.singleFile(
        id = "futo-asr4all-metadata",
        displayName = "FUTO asr4all ONNX metadata",
        slot = SlotName.LIVE_ASR,
        repo = "futo-org/asr4all-l-plus",
        revision = "229adef94973de1ee8d7ff8becec3278479cd4d3",
        file = "onnx/metadata.json",
        sha256 = "3b86876ea902f0f7d5dc306d2be8408087e2f200dbb3a3699f5779844ddb5cec",
        bytes = 91_195,
        licence = Licence.APACHE_2,
        credit = "FUTO asr4all-l-plus ONNX metadata (vocabulary, tier and cache shapes).",
        evidence = "$PINS#live-asr-futo-asr4all-stream-c16r4",
        residentBytes = 91_195
    )

    val futoSvGraph = CataloguePins.singleFile(
        id = "futo-asr4all-sv-graph",
        displayName = "FUTO asr4all sv graph (ONNX)",
        slot = SlotName.SPEAKER_EMBEDDING,
        repo = "futo-org/asr4all-l-plus",
        revision = "229adef94973de1ee8d7ff8becec3278479cd4d3",
        file = "onnx/sv.onnx",
        sha256 = "bf4c1244ca405833ffe2fda4f6cde19fb95461fe108e7c40adba1057d8271ef9",
        bytes = 316_266,
        licence = Licence.APACHE_2,
        credit = "FUTO asr4all-l-plus speaker-verification head (FUTO Ethical Use 1.0; graph and heads by FUTO).",
        evidence = "$PINS#speaker-embedding-futo-asr4all-sv",
        residentBytes = 316_266
    )

    val lfm3Notes = CataloguePins.singleFile(
        id = "notes-lfm3-1.7b-int4-litertlm",
        displayName = "LFM3-1.7B mixed int4 (LiteRT-LM)",
        slot = SlotName.NOTES,
        repo = "litert-community/LFM3-1.7B-LiteRT",
        revision = "9bbda264c623f30c905b9c247761ee7463f2b00d",
        file = "LFM3-1.7B_mixed_int4_ekv4096.litertlm",
        sha256 = "327486bf01d0b1eefd727b7aadec8627a2b8db143349262857ac98403109d72b",
        bytes = 1_441_629_120,
        licence = Licence.LFM1_0,
        credit = "LFM3-1.7B by Liquid AI (LFM Open License 1.0); LiteRT-LM conversion by the LiteRT community.",
        evidence = "$PINS#notes-lfm3-1.7b-int4",
        residentBytes = 2_300_000_000
    )

    val speakoflow = CataloguePins.singleFile(
        id = "speakoflow-mini-08b-q4-k-m-gguf",
        displayName = "SpeakoFlow Mini 0.8B Q4_K_M (llama.cpp)",
        slot = SlotName.DICTATION,
        repo = "SpeakoFlow/speakoflow-mini",
        revision = "835431771f72820251fe6c6b4b07f12b000e2647",
        file = "SpeakoFlow-Mini-0.8B-Q4_K_M.gguf",
        sha256 = "530e0a5d4e9314e3bae2c92aecf3ab39ca48e8cfecac41372058f9fcb742329d",
        bytes = 541_903_616,
        licence = Licence.APACHE_2,
        credit = "SpeakoFlow Mini by Abhishek Barali (Apache-2.0); a Qwen3.5-0.8B LoRA finetune quantised to GGUF.",
        evidence = "$PINS#dictation-speakoflow-mini-0-8b-q4-k-m",
        residentBytes = 1_109_000_000
    )

    val embeddingGemma = CataloguePins.singleFile(
        id = "embeddinggemma-2-text-q8-0-gguf",
        displayName = "EmbeddingGemma 2 text Q8_0 (llama.cpp)",
        slot = SlotName.EMBEDDING,
        repo = "ggml-org/embeddinggemma-2-GGUF",
        revision = "58faf90940886df2d62be555c8765d00dac362c5",
        file = "embeddinggemma-2-Q8_0.gguf",
        sha256 = "2188ac1deca4b77dffefd603c2776a9d76d9d74ec01841392982ebb840b09135",
        bytes = 309_855_456,
        licence = Licence.APACHE_2,
        credit = "EmbeddingGemma 2 by Google (Apache-2.0); GGUF Q8_0 by ggml-org.",
        evidence = "$PINS#embedding-embeddinggemma-2-q8-0"
    )

    /** Gemma 4 E2B + the two English meeting-notes LoRAs (llama.cpp GGUF adapters). */
    val gemma4E2bBase = CataloguePins.singleFile(
        id = "notes-gemma4-e2b-q4-k-m-gguf",
        displayName = "Gemma 4 E2B Q4_K_M (llama.cpp)",
        slot = SlotName.NOTES,
        repo = "unsloth/gemma-4-E2B-it-GGUF",
        revision = "0314792d7f1f7e229411f620751375812bb9faf2",
        file = "gemma-4-E2B-it-Q4_K_M.gguf",
        sha256 = "740185b21d22ceb83a11c3aa62ad5842ef32c70f6096d756bbee85a1e4ec34b8",
        bytes = 3_106_738_272,
        licence = Licence.APACHE_2,
        credit = "Gemma 4 E2B by Google DeepMind (Apache-2.0); GGUF Q4_K_M by Unsloth.",
        evidence = "$PINS#notes-gemma4-e2b",
        residentBytes = 3_200_000_000
    )

    val gemma4NotesLora = CataloguePins.singleFile(
        id = "notes-gemma4-e2b-live-lora",
        displayName = "Gemma 4 E2B live-notes LoRA",
        slot = SlotName.NOTES,
        repo = "praveenvnktsh00/minutes-notes-gemma4-e2b",
        revision = "26e43164be08b254d16e65ed6951b28cd223483b",
        file = "minutes-notes-lora-v3.gguf",
        sha256 = "5f7d625017112df3c18df7bc1bd5a5ffe3b017946345c59aa6337eba8754d2c9",
        bytes = 52_368_064,
        licence = Licence.APACHE_2,
        credit = "Minutes live-notes LoRA by praveenvnktsh00 (Apache-2.0), trained on AMI (CC-BY-4.0).",
        evidence = "$PINS#notes-gemma4-e2b",
        residentBytes = 52_368_064
    )

    val gemma4TidyLora = CataloguePins.singleFile(
        id = "notes-gemma4-e2b-tidy-lora",
        displayName = "Gemma 4 E2B tidy-notes LoRA",
        slot = SlotName.NOTES,
        repo = "praveenvnktsh00/minutes-tidy-gemma4-e2b",
        revision = "99a97ae03f97fd72caf209e0e22c4756ecfe768e",
        file = "minutes-tidy-lora.gguf",
        sha256 = "1d96c706130435f2f29591e3b777acade419630f3b0e07d2f26b1fd1d4bb703d",
        bytes = 52_368_064,
        licence = Licence.APACHE_2,
        credit = "Minutes tidy-notes LoRA by praveenvnktsh00 (Apache-2.0), trained on AMI (CC-BY-4.0).",
        evidence = "$PINS#notes-gemma4-e2b",
        residentBytes = 52_368_064
    )
}
