package com.kiku.ml.audio

import android.content.res.AssetManager

/** One 16 kHz, unit-PCM frame in and out. Use sequentially on one mic or cleanup worker, then close. */
fun interface AudioWindow : AutoCloseable {
    fun run(input: FloatArray): FloatArray
    override fun close() = Unit
}

/** Fixed APK graphs. Neither a missing graph nor an incompatible build authorizes a substitute. */
enum class AudioGraph(
    val samples: Int,
    internal val asset: String,
    internal val bytes: Long,
    internal val sha256: String
) {
    // https://www.modelscope.cn/models/Kara251/RVC-Fabric-NearField (model card, 2026-12-20).
    NEAR_FIELD(
        256, "environment/nearfield_v5.onnx", 5_693_672,
        "e07c819ce2c02b773daadb845f4fcff3efb94a9d31d68dd69237946a7c101661"
    ),
    // Local opset 17 export, 2026-12-20: https://www.modelscope.cn/models/iic/ClearerVoice-Studio
    // FRCRN_SE_16K/last_best_checkpoint.pt at ace83fa252685f9fbd2610ef8422462aea0b83de.
    FRCRN(
        32_000, "environment/frcrn_se_16k.onnx", 54_886_798,
        "2b5e2958e472b2ddd17a0f70d02cca67e0347660e1ed567fc16234e26f618973"
    );

    /** Verify and create a fresh session on its owning worker. Never share state across meetings. */
    fun open(assets: AssetManager): AudioWindow = openAudioWindow(this, assets)
}
