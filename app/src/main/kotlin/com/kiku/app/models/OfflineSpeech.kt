package com.kiku.app.models

import com.kiku.app.BuildConfig
import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.pipeline.model.CataloguePack
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.VoxNexusDownload

/** APK editions have their own application IDs and store. Never repoint a network pin at different bytes. */
internal object OfflineSpeech {
    val bundled = BuildConfig.OFFLINE_EDITION.isNotEmpty()
    private const val W8 = "2fb0bc876814f7c3d97a330b96a2dfaf1ef0d2772d93d8546e63cb15ef39aa31"
    private const val FAST = "69d055ac85b2f9238d96f86866cc81da75b98f8ecf8e95159504838c688c016c"
    private const val DIARIZEN = "85ea7339fde270aa7ae736de4ff55cf64e81dccadef6bd588e57d85ede343fa7"

    fun packs(full: Boolean): List<CataloguePack> {
        val selected = listOf("vad-silero-v5", "speaker-campplus-zh-en", KikuCatalogue.VERIFIED_FINAL,
            VoxNexusDownload.PACK_ID) + if (full) listOf("notes-qwen3.5-0.8b-q4", "embedding-embeddinggemma-2-q8")
            else emptyList()
        return selected.map { id ->
            val entry = KikuCatalogue.packs.single { it.pack.id == id }.copy(defaultForSlot = true)
            val pack = entry.pack
            when (id) {
                VoxNexusDownload.PACK_ID -> entry.copy(
                    pack = pack.copy(
                        description = "VoxNexus for English and Mandarin, Scicom for mixed speech, Malay and Tamil. " +
                            "DiariZen by BUT Speech@FIT (Jiangyu Han et al.) is for non-commercial use only " +
                            "(CC BY-NC 4.0).",
                        artifacts = pack.artifacts + compact() + diarizen()
                    ),
                    residentBasis = "DiariZen: rounded-up peak probe process PSS including overhead; " +
                        "all other models: installed weights, including lazy models."
                )
                KikuCatalogue.VERIFIED_FINAL -> entry.copy(
                    pack = pack.copy(
                        displayName = "Scicom v6 · AmberNet · Kroko XL · SenseVoiceSmall",
                        description = "Checks uncertain languages and refines final turns on this device. " +
                            "Kroko XL for English and SenseVoiceSmall for Mandarin only. " +
                            "YAMNet sound events and emotion2vec+ vocal expression are for playback only.",
                        artifacts = pack.artifacts.map(::compactVerifier) + englishFinal() + mandarinFinal() +
                            acousticPlayback()
                    ),
                    residentBasis = "SenseVoiceSmall graph: rounded-up sampled process PSS including overhead; " +
                        "other ASR files: installed weights, including lazy models. Excludes separate playback: " +
                        "YAMNet and emotion2vec+ sampled 96,035 and 315,672 KiB process PSS without ASR."
                )
                else -> entry
            }
        }
    }

    private const val YAMNET_CREDIT = "Google MediaPipe YAMNet v1, unmodified. Apache-2.0. " +
        "https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite"
    private const val EMOTION_CREDIT = "emotion2vec+ Base by Ziyang Ma et al. " +
        "https://huggingface.co/emotion2vec/emotion2vec_plus_base " +
        "ONNX export and classification head by pankotaro. Dynamic INT8 projection weights by Kiku. " +
        "https://huggingface.co/pankotaro/emotion2vec-plus-base-onnx/tree/334d4376993c381f059cc36d2c6ed05cbfec5ca1 " +
        "FunASR Model License v1.1 · https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE"

    // Separate CPH2663 probes, no ASR: 96,035 KiB / 315,672 KiB process PSS, rounded up. Head: file bytes.
    private fun acousticPlayback() = listOf(
        playback("yamnet.tflite", 4_126_810, 100_000_000, Licence.APACHE_2, YAMNET_CREDIT,
            "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf"),
        playback("emotion2vec-dynamic.onnx", 117_818_985, 330_000_000, Licence.FUNASR_MODEL_1_1, EMOTION_CREDIT,
            "27387c435c0b73794b50821a9cd76bbf10dabf74da36a3325c2aa22a7cf4a245"),
        playback("emotion2vec_head.json", 128_472, 128_472, Licence.FUNASR_MODEL_1_1, EMOTION_CREDIT,
            "69666ff0d2873f016f5a8187b685e32a2c419130876bf97b069c981c44cfe02c"),
    )

    private fun playback(name: String, bytes: Long, resident: Long, licence: Licence, credit: String, sha: String) =
        ModelArtifact(name, Deliverable(
            id = "playback-$name", displayName = "Playback · $name", slot = SlotName.FINAL_ASR,
            pinnedUrl = "apk://kiku/resolve/$sha/$name", sha256 = sha, downloadBytes = bytes, residentBytes = resident,
            licence = licence, credit = credit, licenceCheckedOn = "2026-12-18", experimental = true,
            evidence = "docs/verification/hf-acoustic-models.md"
        ), playbackOnly = true)

    private fun compactVerifier(item: ModelArtifact): ModelArtifact {
        if (item.name != "ambernet.onnx") return item
        return item.copy(deliverable = item.deliverable.copy(
            id = "ambernet-lid-w8", pinnedUrl = "apk://kiku/resolve/$W8/ambernet_w8.onnx",
            sha256 = W8, downloadBytes = 30_926_026, residentBytes = 30_926_026,
            credit = item.deliverable.credit + " Local W8 conversion of revision 3b7b3fbf.",
            evidence = "docs/verification/hf-ambernet.md"
        ))
    }

    private const val KROKO = "https://huggingface.co/Banafo/Kroko-ASR-XL-EN-Offline/resolve/" +
        "ed4e1293ec57ee878b493420f63d92fca5d4d998/"

    private fun englishFinal() = listOf(
        english("encoder.onnx", 154671466, "3e864308027e5ed5c37e02e00d428135dc77327f1c77d83d4e8c58c568527c36"),
        english("decoder.onnx", 1560525, "5ae0ea55c5f1c1c721292d14e4927ba354fa523389f3a02c4f1c0ed809049f32"),
        english("joiner.onnx", 1026998, "268ebdb431c1d82d3fa3a7166b7404524461ef7ed784a1c121b3a0c7665ba8d4"),
        english("tokens.txt", 10572, "5dc1d3409f4092a5b896284c2f51c00b654241a1a93a126e0409c852eace8051"),
    )

    private fun english(name: String, bytes: Long, sha: String) = ModelArtifact("kroko-$name", Deliverable(
        id = "kroko-xl-en-$name", displayName = "Kroko XL English · $name", slot = SlotName.FINAL_ASR,
        pinnedUrl = KROKO + name, sha256 = sha, downloadBytes = bytes, residentBytes = bytes,
        licence = Licence.KROKO_COMMUNITY, licenceCheckedOn = "2026-12-18",
        credit = "Speech recognition by Kroko.ai · Copyright (c) 2026 Banafo EOOD",
        evidence = "docs/verification/hf-kroko.md"
    ))

    private const val SENSEVOICE = "https://huggingface.co/csukuangfj/" +
        "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/"

    private fun mandarinFinal() = listOf(
        // Round the largest isolated CPH2663 process PSS sample (407,210 KiB) up, not down to file size.
        mandarin("sensevoice.int8.onnx", "model.int8.onnx", 239_233_841, 420_000_000,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
        mandarin("sensevoice-tokens.txt", "tokens.txt", 315_894, 315_894,
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
    )

    private fun mandarin(name: String, source: String, bytes: Long, resident: Long, sha: String) =
        ModelArtifact(name, Deliverable(
            id = "sensevoice-small-zh-$source", displayName = "SenseVoiceSmall Mandarin · $source",
            slot = SlotName.FINAL_ASR, pinnedUrl = SENSEVOICE + source, sha256 = sha,
            downloadBytes = bytes, residentBytes = resident,
            licence = Licence.FUNASR_MODEL_1_1, licenceCheckedOn = "2026-12-18",
            credit = "SenseVoiceSmall by FunAudioLLM, Alibaba Group. Sherpa-ONNX INT8 export by csukuangfj. " +
                "https://huggingface.co/FunAudioLLM/SenseVoiceSmall/tree/4fc3c8672be577c524b60dc91b119a70f164ded1 " +
                "FunASR Model License v1.1 · https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE",
            experimental = true, evidence = "docs/verification/hf-acoustic-models.md"
        ))

    private fun compact() = ModelArtifact("compact.onnx", Deliverable(
        id = "convtasnet-libri2mix-clean-w8", displayName = "Conv-TasNet 16 kHz W8",
        slot = SlotName.LIVE_ASR, pinnedUrl = "apk://kiku/resolve/$FAST/convtasnet_w8.onnx",
        sha256 = FAST, downloadBytes = 5_722_909, residentBytes = 5_722_909, licence = Licence.CC_BY_SA_4,
        credit = "Conv-TasNet Libri2Mix (JorisCos), ONNX by welcomyou, W8 conversion by Kiku. " +
            "https://huggingface.co/welcomyou/convtasnet-libri2mix-16k-onnx/tree/" +
            "da50e0fa7789356790994bc898290134fef5d42d " +
            "https://creativecommons.org/licenses/by-sa/4.0/",
        licenceCheckedOn = "2026-12-18", experimental = true, evidence = "docs/verification/hf-lightsep.md"
    ))

    private fun diarizen() = ModelArtifact("diarizen.onnx", Deliverable(
        id = "diarizen-wavlm-large-s80-md-v2-int8", displayName = "DiariZen · non-commercial use only",
        slot = SlotName.LIVE_ASR, pinnedUrl = "apk://kiku/resolve/$DIARIZEN/diarizen.onnx",
        // Peak probe process PSS was 1,119,625 KiB including overhead, not just the weights (2026-12-18).
        sha256 = DIARIZEN, downloadBytes = 109_386_067, residentBytes = 1_150_000_000,
        licence = Licence.CC_BY_NC_4, licenceCheckedOn = "2026-12-18",
        credit = "DiariZen WavLM Large S80 MD v2 by BUT Speech@FIT, Jiangyu Han et al. " +
            "Converted by Kiku to ONNX with dynamic INT8 projection weights. " +
            "CC BY-NC 4.0 · non-commercial use only. https://creativecommons.org/licenses/by-nc/4.0/ " +
            "https://huggingface.co/BUT-FIT/diarizen-wavlm-large-s80-md-v2/tree/" +
            "027b3e221b9d81dce2be794084f1dbd3ba2da403",
        experimental = true, evidence = "docs/verification/hf-diarizen.md"
    ))
}
