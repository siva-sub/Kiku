package com.kiku.pipeline.model

import com.kiku.core.Licence
import com.kiku.core.SlotName

/** Checked 2026-12-18 against actual downloaded bytes; sources in docs/research/model-catalogue-pins.md. */
internal object CatalogueSpecialists {
    const val LIVE = "live-voxnexus-en-zh-int8"
    const val SPEAKER = "speaker-campplus-zh-en"
    private const val BASIS = "All installed weights counted, including lazy models; phone peak RSS not measured."

    private class Source(
        val repo: String,
        val revision: String,
        val credit: String,
        val licence: Licence = Licence.APACHE_2,
        val slot: SlotName = SlotName.LIVE_ASR
    ) {
        fun pin(name: String, path: String, bytes: Long, sha: String): ModelArtifact {
            val speaker = slot == SlotName.SPEAKER_EMBEDDING
            val id = if (speaker) "campplus-zh-en-192-53cab20b" else "routed-${name.replace('.', '-')}"
            val evidence = "${CataloguePins.EVIDENCE}#${if (speaker) SPEAKER else LIVE}"
            val entry = CataloguePins.deliverable(
                id, name, slot, repo, revision, path, sha, bytes, licence, credit, evidence, experimental = true
            ).copy(licenceCheckedOn = "2026-12-18")
            return ModelArtifact(name, entry)
        }
    }

    private val lid = Source(
        "doanhlt/cabin-lid-ecapa-voxlingua107-onnx",
        "44f3fb4facf01d97d1c3342807eaf15150b271d2",
        "SpeechBrain VoxLingua107 ECAPA; INT8 ONNX by doanhlt."
    )

    private val english = Source(
        "voxnexusai/VoxNexus-ASR-en-24M-v1",
        "4e25a9508c73841d9cf364dc3e807095a3cc2410",
        "Powered by VoxNexus. Community License 1.0; commercial use requires registration.", Licence.VOXNEXUS_COMMUNITY
    )

    private val mandarin = Source(
        "voxnexusai/VoxNexus-ASR-zh-28M-v1",
        "7f6646a3e3958a53f79a0959e31db25fe3bf2777",
        "Powered by VoxNexus. Community License 1.0; commercial use requires registration.", Licence.VOXNEXUS_COMMUNITY
    )

    private val regional = Source(
        "Scicom-intl/Tiny-Malaysian-STT-Transducer",
        "2468e86fe1110cf9ce546ec97a5923b30db9183e",
        "Scicom International Tiny Malaysian STT Transducer, 640 ms."
    )

    private val detector = Source(
        "onnx-community/pyannote-segmentation-3.0",
        "733a93b6473d019a773298e08cefa686894b1854",
        "pyannote segmentation 3.0, full-context ONNX by onnx-community.", Licence.MIT
    )

    private val separator = Source(
        "dellusional/sepformer-wsj02mix-int8-onnx",
        "183c54cd3d3b791a8acb7fc1defb83106865f26b",
        "SpeechBrain SepFormer WSJ0-2Mix; INT8 ONNX by dellusional."
    )

    private val campPlus = Source(
        "csukuangfj/speaker-embedding-models",
        "7829dca2f727a909e19d85983779c16db91a8f98",
        "3D-Speaker CAM++ Chinese-English, iic; sherpa-onnx export.", slot = SlotName.SPEAKER_EMBEDDING
    )

    val live = CataloguePack(
        ModelPack(
            LIVE, "Live speech — English, Mandarin, Malay & Tamil",
            SlotName.LIVE_ASR, ModelRuntime.SHERPA_ROUTED_TRANSDUCER,
            artifacts = listOf(
                detector.pin("overlap.onnx", "onnx/model.onnx",
                    5986908L, "057ee564753071c0b09b5b611648b50ac188d50846bff5f01e9f7bbf1591ea25"),
                separator.pin("sepformer_int8.onnx", "sepformer_int8.onnx",
                    29927349L, "c28ef4168295b182fbf4b18b3c5743d649d39cbf7e0eee8b0e49a653f35bcb5e"),
                lid.pin("ecapa.int8pc.onnx", "ecapa.int8pc.onnx",
                    21934402L, "adcbcbfdd50e9116adb2885ccef4d328706ef9e3fecc3dd76fbb9471941240c0"),
                lid.pin("labels.txt", "labels.txt",
                    1312L, "0e81818d853af7cb2c71f4079a42e9ea938f04256a4dded713cd9a427fc99775"),
                english.pin("en-decoder.onnx", "int8/decoder.onnx",
                    671761L, "48304c8f7780b9aa4dc5b500649a85196eebc7d35bc6a5f4474f617a1b5d941e"),
                english.pin("en-encoder.onnx", "int8/encoder.onnx",
                    26217513L, "a5446e4c78ae4b3aa1069423e2f3f48f3d84abe1ea42db3e61e0e8f581819023"),
                english.pin("en-joiner.onnx", "int8/joiner.onnx",
                    391513L, "81aa3e008fb45219f626da29f1a135e894b5bffa6fdc298e74e067b60fbb5d86"),
                english.pin("en-tokens.txt", "int8/tokens.txt",
                    7874L, "c3a1239dd3078f0fed1104c6cc51c2eccfcfec0a0b7db1bf5097cc30acdd889a"),
                mandarin.pin("zh-decoder.onnx", "int8/decoder.onnx",
                    1820689L, "51649c6b641bba7da262cebd2dff269ed689d5d625edf3ce1f595963e82328ed"),
                mandarin.pin("zh-encoder.onnx", "int8/encoder.onnx",
                    26217513L, "f6c6ccd87bdd771299860025569e24effe15f2bec77fceb0232a7cfe46d5d069"),
                mandarin.pin("zh-joiner.onnx", "int8/joiner.onnx",
                    1549417L, "aec310e8b7de8d6b4ec45983f02db729da08d5dda75343c9ed79e4efea399683"),
                mandarin.pin("zh-tokens.txt", "int8/tokens.txt",
                    30819L, "f1bb5cff96ac160fbe823b2d55875d8c4f412103a5213ea8731546a2e95724a3"),
                regional.pin("sg-decoder.onnx", "streaming/640ms/decoder.int8.onnx",
                    6672512L, "4402a37175b5e3c3c0c0c043757a491dd20e67347c55d90d3d3e0dec9b7a842e"),
                regional.pin("sg-encoder.onnx", "streaming/640ms/encoder.int8.onnx",
                    38973506L, "ff00dadbadbc3a7ad06ffb4110fb84c84e9986a9996453790d3719264e32af9a"),
                regional.pin("sg-joiner.onnx", "streaming/640ms/joiner.int8.onnx",
                    3584346L, "10c7a3acb2af86c36d26c8d4d37318ef9c546bb8707db9c0e6e47943d68522fe"),
                regional.pin("sg-tokens.txt", "streaming/640ms/tokens.txt",
                    75767L, "5e45859f93c2ee11bbc52cd8394a1c845814f7110fb25b25b68441187d585604")
            ),
            experimental = true,
            description = "VoxNexus English / Mandarin, Scicom for mixed, Malay and Tamil speech. " +
                "Requires Hugging Face access and the specialists build. Keeps routed text after stop."
        ),
        defaultForSlot = false, residentBasis = BASIS
    )

    private fun offlineFile(part: String, bytes: Long, sha: String): ModelArtifact {
        val file = if (part == "tokens") "tokens.txt" else "$part.int8.onnx"
        val entry = CataloguePins.deliverable(
            "scicom-v6-$part", file, SlotName.FINAL_ASR, regional.repo, regional.revision, file, sha, bytes,
            Licence.APACHE_2, "Scicom International Tiny Malaysian STT Transducer, offline v6.",
            "${CataloguePins.EVIDENCE}#${KikuCatalogue.REGIONAL_FINAL}", experimental = true
        ).copy(licenceCheckedOn = "2026-12-18")
        return ModelArtifact(file, entry)
    }

    val regionalFinal = CataloguePack(
        ModelPack(
            KikuCatalogue.REGIONAL_FINAL, "Final ASR — Scicom regional v6",
            SlotName.FINAL_ASR, ModelRuntime.SHERPA_OFFLINE_TRANSDUCER,
            artifacts = listOf(
                offlineFile("encoder", 39551017L,
                    "74b67d9650ab7f6d4452c2fde0a0a63637ca2fd3b66048f4c94a40dd39f8267c"),
                offlineFile("decoder", 6672512L,
                    "4402a37175b5e3c3c0c0c043757a491dd20e67347c55d90d3d3e0dec9b7a842e"),
                offlineFile("joiner", 3584346L,
                    "10c7a3acb2af86c36d26c8d4d37318ef9c546bb8707db9c0e6e47943d68522fe"),
                offlineFile("tokens", 75767L,
                    "5e45859f93c2ee11bbc52cd8394a1c845814f7110fb25b25b68441187d585604"),
            ),
            experimental = true,
            description = "Buffered Mandarin, English, Malay and Tamil corrections. " +
                "With live specialists, retries only non-overlapping regional turns."
        ),
        defaultForSlot = false, residentBasis = BASIS
    )

    private fun amberFile(name: String, file: String, id: String, size: Long, sha: String): ModelArtifact {
        val entry = CataloguePins.deliverable(
            id, name, SlotName.FINAL_ASR, "surogate/ambernet-langid",
            "3b7b3fbfcc51753745f1d9abd107c9530c391d5b", file, sha, size, Licence.NVIDIA_NGC,
            "NVIDIA NeMo AmberNet language identification; ONNX export by surogate.",
            "${CataloguePins.EVIDENCE}#${KikuCatalogue.VERIFIED_FINAL}", experimental = true
        ).copy(licenceCheckedOn = "2026-12-18")
        return ModelArtifact(name, entry)
    }

    val verifiedFinal = regionalFinal.copy(
        pack = regionalFinal.pack.copy(
            id = KikuCatalogue.VERIFIED_FINAL, displayName = "Final ASR — Scicom v6 + AmberNet",
            description = "With live specialists, verify uncertain English or Mandarin per voice before " +
                "buffered replay. Otherwise use Scicom v6.",
            artifacts = regionalFinal.pack.artifacts + listOf(
                amberFile("ambernet.onnx", "ambernet.onnx", "ambernet-lid-onnx", 116895058L,
                    "67641cf58c92174b40e0bb8988cc1963464d5ec7539c5e11c1a867e91ad35811"),
                amberFile("ambernet.json", "config.json", "ambernet-lid-config", 2534L,
                    "2dc3ddbb0eb454c2390f358cb1dc983a0f34e109177cf1b1c5a229826c88788b"),
            )
        )
    )

    val speaker = CataloguePack(
        ModelPack(
            SPEAKER, "Voiceprints — CAM++ Chinese & English",
            SlotName.SPEAKER_EMBEDDING, ModelRuntime.SHERPA_SPEAKER_EMBEDDING,
            artifacts = listOf(
                campPlus.pin("3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
                    "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
                    28281165L, "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b")
            ),
            experimental = true,
            description = "3D-Speaker CAM++ (192 dimensions). Re-enrol after switching models; " +
                "old profiles are incompatible."
        ),
        defaultForSlot = false, residentBasis = BASIS
    )

}
