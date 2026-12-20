package com.kiku.ml.audio

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OnlineSpeechDenoiserConfig
import java.io.FileNotFoundException

/** One streaming session. Only the single microphone processing worker owns this model and its cache. */
class EnvironmentModel private constructor(private val engine: OnlineSpeechDenoiser) : AutoCloseable {
    fun run(input: FloatArray): FloatArray = engine.run(input, RATE).samples
    fun flush(): FloatArray = engine.flush().samples
    override fun close() = engine.release()

    companion object {
        private const val RATE = 16000
        // Ceva-IP/DPDFNet dd6818d, 16 kHz, 160-sample hops; measured in docs/reversible-cleanup.md.
        private const val ASSET = "environment/dpdfnet2.onnx"

        fun open(assets: AssetManager): EnvironmentModel? {
            try {
                assets.open(ASSET).use { check(it.read() != -1) }
            } catch (_: FileNotFoundException) {
                return null // Weight-free debug builds use the conservative local filter.
            }
            val model = OfflineSpeechDenoiserModelConfig(
                dpdfnet = OfflineSpeechDenoiserDpdfNetModelConfig(ASSET, 5f),
                numThreads = 1
            )
            val engine = OnlineSpeechDenoiser(assets, OnlineSpeechDenoiserConfig(model))
            if (engine.sampleRate != RATE || engine.frameShiftInSamples != 160) {
                engine.release()
                return null
            }
            return EnvironmentModel(engine)
        }
    }
}
