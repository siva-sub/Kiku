package com.kiku.pipeline.model

import com.kiku.core.Licence
import com.kiku.core.SlotName

/** Moonshine Medium streaming ASR + its streaming VBx diarization assets. */
internal object CatalogueMoonshineDeliverables {

    private const val EVIDENCE = "docs/research/model-catalogue-pins.md#live-moonshine-medium"
    private const val BASE = "https://download.moonshine.ai/model/medium-streaming-en/quantized_26_08_21"
    private const val DIAR = "https://download.moonshine.ai/model/diarization-community1"

    private val encoder = CataloguePins.deliverable(
        id = "moonshine-medium-encoder",
        displayName = "Moonshine Medium encoder",
        slot = SlotName.LIVE_ASR,
        repo = "moonshine-ai/moonshine",
        revision = "quantized_26_08_21",
        file = "encoder.ort",
        sha256 = "12915e76ebac7dd287c5ea63965d06103a53ba1ce242a4a34f318f3958c60c37",
        bytes = 94_705_376,
        licence = Licence.MIT,
        credit = "Moonshine Medium Streaming (MIT); diarization community-1 (CC-BY-4.0).",
        evidence = EVIDENCE
    ).copy(licenceCheckedOn = "2026-11-02")

    val encoderOrt = encoder.copy(pinnedUrl = "$BASE/encoder.ort")
    val adapterOrt = CataloguePins.sibling(
        "moonshine-medium-adapter", "Moonshine adapter", encoder, "$BASE/adapter.ort",
        "3f2a287def57cc094367a0eec3c4f5fc36a32ec420e86764b696920991b20281", 3_651_296
    )
    val crossKvOrt = CataloguePins.sibling(
        "moonshine-medium-cross-kv", "Moonshine cross attention cache", encoder, "$BASE/cross_kv.ort",
        "642f6e21cd305be79342207c6f9e6b681d469d55bc48c72b27b84846fb71fd1e", 11_643_776
    )
    val decoderKvOrt = CataloguePins.sibling(
        "moonshine-medium-decoder-kv", "Moonshine decoder cache", encoder, "$BASE/decoder_kv.ort",
        "193bb366492b74fc4ad338c6778e8d8eb916aaa11b5aa264f9057f4db7759486", 146_972_408
    )
    val frontendModelOrt = CataloguePins.sibling(
        "moonshine-medium-frontend-model", "Moonshine frontend graph", encoder, "$BASE/frontend.model.ort",
        "95768855c70c8251eeecc05fedf69999da1b8ab16f605c9f457fd3354b0ad6b5", 28_720
    )
    val frontendWeightsOrt = CataloguePins.sibling(
        "moonshine-medium-frontend-weights", "Moonshine frontend weights", encoder, "$BASE/frontend.weights.ort",
        "5ac941f490cbe035b335b99a414cc393d62d4c6f9f2423495b286870d271d709", 11_889_560
    )
    val streamingConfig = CataloguePins.sibling(
        "moonshine-medium-streaming-config", "Moonshine streaming configuration", encoder,
        "$BASE/streaming_config.json",
        "28e83b7a28e91472692a035e0dae3116422ae43aeb2bef5ed822c44ce89b88af", 513
    )
    val tokenizer = CataloguePins.sibling(
        "moonshine-medium-tokenizer", "Moonshine tokenizer", encoder, "$BASE/tokenizer.bin",
        "6884b35fd6377d4c4d32336a0bc152f36b64d1e45b6503683cdc238250a8472d", 249_974
    )
    val segmentation = CataloguePins.sibling(
        "moonshine-medium-diarization-segmentation", "pyannote community-1 segmentation", encoder,
        "$DIAR/segmentation.ort",
        "9715e3996ef181252aa1cc0c9398060f42b2c984c2fb65e3604262555e2efb1a", 1_594_080
    ).copy(licence = Licence.CC_BY_4)
    val embedding = CataloguePins.sibling(
        "moonshine-medium-diarization-embedding", "pyannote community-1 speaker embedding", encoder,
        "$DIAR/embedding.ort",
        "6e4af7d49562e6e7042672e444d6394935cb2c23c3a7dd4919da45922b91735b", 6_975_920
    ).copy(licence = Licence.CC_BY_4)
}
