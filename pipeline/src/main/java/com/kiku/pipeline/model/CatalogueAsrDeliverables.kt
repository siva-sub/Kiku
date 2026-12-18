package com.kiku.pipeline.model

import com.kiku.core.Licence
import com.kiku.core.SlotName

/** The pinned ASR files. Sizes and digests are the registry values recorded on 2026-10-25. */
internal object CatalogueAsrDeliverables {

    private const val PINS = CataloguePins.EVIDENCE

    /** Live default: CC-BY-4.0, true streaming, small enough to leave room for the final pass. */
    val liveCtcModel = CataloguePins.deliverable(
        id = "live-fastconformer-ctc-en-80ms-int8",
        displayName = "NVIDIA NeMo FastConformer streaming CTC EN 80 ms int8",
        slot = SlotName.LIVE_ASR,
        repo = "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-ctc-en-80ms-int8",
        revision = "2253b9ace8a22074f5e5f0fe9102c248185c34dd",
        file = "model.int8.onnx",
        sha256 = "bf402c371a293707e90413c5df85484c8bc3aaa7081289c0007aab5ee8ac8e22",
        bytes = 132_048_406,
        licence = Licence.CC_BY_4,
        credit = "NVIDIA NeMo FastConformer streaming CTC (CC-BY-4.0); int8 export by k2-fsa/sherpa-onnx.",
        evidence = "$PINS#live-fastconformer-ctc-en-80ms-int8"
    )

    val liveCtcTokens = CataloguePins.tokens(
        id = "live-fastconformer-ctc-en-80ms-tokens",
        slot = SlotName.LIVE_ASR,
        repo = "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-ctc-en-80ms-int8",
        revision = "2253b9ace8a22074f5e5f0fe9102c248185c34dd",
        bytes = 11_896,
        sha256 = "618dc110fc2213886b52e063ff42329bbdf37a266ca7705184090fa5f39f3131",
        licence = Licence.CC_BY_4,
        credit = "NVIDIA NeMo FastConformer vocabulary (CC-BY-4.0).",
        evidence = "$PINS#live-fastconformer-ctc-en-80ms-int8"
    )

    /** OpenMDW-1.1; Experimental and never default until licence review and reference-phone evidence (ADR-0012). */
    private const val NEMOTRON_REPO =
        "csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11"
    private const val NEMOTRON_REV = "ab43d895f5985b1bbab8b6eac8607fcdc05343f3"

    val nemotronEncoder = CataloguePins.deliverable(
        id = "nemotron-3.5-asr-streaming-0.6b-560ms-int8-encoder",
        displayName = "Nemotron 3.5 ASR Streaming 0.6B int8 encoder",
        slot = SlotName.LIVE_ASR,
        repo = NEMOTRON_REPO,
        revision = NEMOTRON_REV,
        file = "encoder.int8.onnx",
        sha256 = "012e9321373af99021415e0b0eb3ec827b4be3153be6f30d9b448fe65e896e68",
        bytes = 657_601_403,
        licence = Licence.OPENMDW_1_1,
        credit = "NVIDIA Nemotron 3.5 ASR Streaming 0.6B (OpenMDW-1.1); int8 export by k2-fsa/sherpa-onnx.",
        evidence = "$PINS#live-nemotron-3.5-asr-streaming-0.6b-560ms-int8",
        experimental = true
    )

    val nemotronDecoder = CataloguePins.sibling(
        id = "nemotron-3.5-asr-streaming-0.6b-560ms-int8-decoder",
        displayName = "Nemotron 3.5 decoder",
        source = nemotronEncoder,
        url = "https://huggingface.co/$NEMOTRON_REPO/resolve/$NEMOTRON_REV/decoder.int8.onnx",
        sha256 = "19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0",
        bytes = 14_978_075
    )

    val nemotronJoiner = CataloguePins.sibling(
        id = "nemotron-3.5-asr-streaming-0.6b-560ms-int8-joiner",
        displayName = "Nemotron 3.5 joiner",
        source = nemotronEncoder,
        url = "https://huggingface.co/$NEMOTRON_REPO/resolve/$NEMOTRON_REV/joiner.int8.onnx",
        sha256 = "4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce",
        bytes = 9_504_438
    )

    val nemotronTokens = CataloguePins.tokens(
        id = "nemotron-3.5-asr-streaming-0.6b-560ms-int8-tokens",
        slot = SlotName.LIVE_ASR,
        repo = NEMOTRON_REPO,
        revision = NEMOTRON_REV,
        bytes = 131_440,
        sha256 = "729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a",
        licence = Licence.OPENMDW_1_1,
        credit = "NVIDIA Nemotron 3.5 vocabulary (OpenMDW-1.1).",
        evidence = "$PINS#live-nemotron-3.5-asr-streaming-0.6b-560ms-int8"
    )

    /** Supported final pass; this is the default final pack while Ultra remains unvalidated on the phone. */
    private const val V3_REPO = "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
    private const val V3_REV = "2bda32ec70b097a55adaa07d9a7173915b43cc78"

    val v3Encoder = CataloguePins.deliverable(
        id = "parakeet-tdt-0.6b-v3-int8-encoder",
        displayName = "Parakeet TDT 0.6B v3 int8 encoder",
        slot = SlotName.FINAL_ASR,
        repo = V3_REPO,
        revision = V3_REV,
        file = "encoder.int8.onnx",
        sha256 = "acfc2b4456377e15d04f0243af540b7fe7c992f8d898d751cf134c3a55fd2247",
        bytes = 652_184_281,
        licence = Licence.CC_BY_4,
        credit = "NVIDIA Parakeet TDT 0.6B v3 (CC-BY-4.0); int8 export by k2-fsa/sherpa-onnx.",
        evidence = "$PINS#final-asr-parakeet-v3-int8"
    )

    val v3Decoder = CataloguePins.sibling(
        id = "parakeet-tdt-0.6b-v3-int8-decoder",
        displayName = "Parakeet v3 decoder",
        source = v3Encoder,
        url = "https://huggingface.co/$V3_REPO/resolve/$V3_REV/decoder.int8.onnx",
        sha256 = "179e50c43d1a9de79c8a24149a2f9bac6eb5981823f2a2ed88d655b24248db4e",
        bytes = 11_845_275
    )

    val v3Joiner = CataloguePins.sibling(
        id = "parakeet-tdt-0.6b-v3-int8-joiner",
        displayName = "Parakeet v3 joiner",
        source = v3Encoder,
        url = "https://huggingface.co/$V3_REPO/resolve/$V3_REV/joiner.int8.onnx",
        sha256 = "3164c13fc2821009440d20fcb5fdc78bff28b4db2f8d0f0b329101719c0948b3",
        bytes = 6_355_277
    )

    val v3Tokens = CataloguePins.tokens(
        id = "parakeet-tdt-0.6b-v3-int8-tokens",
        slot = SlotName.FINAL_ASR,
        repo = V3_REPO,
        revision = V3_REV,
        bytes = 93_939,
        sha256 = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        licence = Licence.CC_BY_4,
        credit = "NVIDIA Parakeet TDT 0.6B v3 vocabulary (CC-BY-4.0).",
        evidence = "$PINS#final-asr-parakeet-v3-int8"
    )

    /** Community int8 export of Ultra. Experimental: no reference-phone run exists yet (ADR-0012/0020). */
    private const val ULTRA_REPO = "tpmaerk/parakeet-ultra-sherpa-onnx-int8"
    private const val ULTRA_REV = "b86784a3a5356cbd126f710b61cd90c5fe5898f1"

    val ultraEncoder = CataloguePins.deliverable(
        id = "parakeet-ultra-int8-encoder",
        displayName = "Parakeet Ultra int8 encoder (community export)",
        slot = SlotName.FINAL_ASR,
        repo = ULTRA_REPO,
        revision = ULTRA_REV,
        file = "encoder.int8.onnx",
        sha256 = "f4d06712d32431b1718eceba2153c314ac4425e8fe708a3534f5e56c5ad53697",
        bytes = 652_282_347,
        licence = Licence.CC_BY_4,
        credit = "Parakeet Ultra by Moondream, built on NVIDIA Parakeet TDT 0.6B v3 (CC-BY-4.0); " +
            "sherpa-onnx int8 conversion by tpmaerk.",
        evidence = "$PINS#final-asr-parakeet-ultra-int8",
        experimental = true
    )

    val ultraDecoder = CataloguePins.sibling(
        id = "parakeet-ultra-int8-decoder",
        displayName = "Parakeet Ultra decoder",
        source = ultraEncoder,
        url = "https://huggingface.co/$ULTRA_REPO/resolve/$ULTRA_REV/decoder.int8.onnx",
        sha256 = "94373c6405c8149d1c9d1e9862514e0e3e88dab1c7de18fac9d5df9c6ba5efdd",
        bytes = 11_845_275
    )

    val ultraJoiner = CataloguePins.sibling(
        id = "parakeet-ultra-int8-joiner",
        displayName = "Parakeet Ultra joiner",
        source = ultraEncoder,
        url = "https://huggingface.co/$ULTRA_REPO/resolve/$ULTRA_REV/joiner.int8.onnx",
        sha256 = "8a71aaccfdba3d451775507a889afd2257d2e754463fd81095a8c8f290f924c2",
        bytes = 6_355_277
    )

    val ultraTokens = CataloguePins.tokens(
        id = "parakeet-ultra-int8-tokens",
        slot = SlotName.FINAL_ASR,
        repo = ULTRA_REPO,
        revision = ULTRA_REV,
        bytes = 93_939,
        sha256 = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        licence = Licence.CC_BY_4,
        credit = "NVIDIA Parakeet TDT 0.6B v3 vocabulary (CC-BY-4.0).",
        evidence = "$PINS#final-asr-parakeet-ultra-int8"
    )

    /** Qwen3-ASR 0.6B int8 LiteRT-LM: final-pass only; 5 s encoder window. */
    val qwen3Asr06b = CataloguePins.deliverable(
        id = "final-qwen3-asr-0.6b-litertlm",
        displayName = "Qwen3-ASR 0.6B int8 LiteRT-LM",
        slot = SlotName.FINAL_ASR,
        repo = "litert-community/Qwen3-ASR-0.6B",
        revision = "80384dfbad4a6cd0c698892395c4664fd122c081",
        file = "qwen3_asr_0.6b_5s_i8.litertlm",
        sha256 = "d4444d51f0c08142f57e16097673150f3ea02900a00b29a58a41f6e7578db251",
        bytes = 959_627_232,
        licence = Licence.APACHE_2,
        credit = "Qwen3-ASR 0.6B (Apache-2.0), converted to LiteRT-LM by the LiteRT community.",
        evidence = "docs/research/model-catalogue-pins.md#final-qwen3-asr-0.6b"
    )

    /** Polyglot-Lion 0.6B v1.5 (Singapore languages), converted to LiteRT-LM by sivasub987. */
    val polyglotLion06b = CataloguePins.deliverable(
        id = "final-polyglot-lion-0.6b-litertlm",
        displayName = "Polyglot-Lion 0.6B v1.5 LiteRT-LM",
        slot = SlotName.FINAL_ASR,
        repo = "sivasub987/polyglot-lion-0.6b-v1.5-litertlm",
        revision = "50d374321f66455df6011162a601a015a2f34c00",
        file = "model.litertlm",
        sha256 = "fdb48ccc25f9780d034dd4d55a32291fcfd6d69dd816d5972bcbfc15ffbc3b67",
        bytes = 1_144_174_464,
        licence = Licence.MIT,
        credit = "Polyglot-Lion fine-tune by Knovel Engineering Lab (MIT); LiteRT-LM conversion by sivasub987; recipe by john-rocky.",
        evidence = "docs/research/model-catalogue-pins.md#final-polyglot-lion-0.6b"
    )
}
