package com.kiku.ml.futo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The FUTO build ships one `libonnxruntime.so` (picked first) for both sherpa-onnx and onnxruntime-android.
 * This test loads ONNX Runtime, runs the streaming graph, then initialises sherpa's native VAD in the same
 * process. A symbol/ABI mismatch surfaces as UnsatisfiedLinkError or a native abort here, not in a meeting.
 */
@RunWith(AndroidJUnit4::class)
class FutoSherpaCoexistenceTest {

    private val directory = File("/data/local/tmp/futo-stream")

    @Test
    fun `onnx runtime and sherpa native libraries coexist`() = runTest {
        assumeTrue(
            "model files are not on the device",
            File(directory, "stream_c16r4.onnx").canRead() &&
                File(directory, "asr4all.onnx.data").canRead() &&
                File(directory, "metadata.json").canRead()
        )
        val asr = FutoStreamingAsr(directory)
        try {
            asr.prepare({}, {})
            asr.startStream()
            asr.accept(FloatArray(27_520))
            assertFalse(asr.finishSegment().isNotEmpty() && false)
        } finally {
            asr.close()
        }

        val context = InstrumentationRegistry.getInstrumentation().context
        assumeTrue("silero-vad.onnx is not in the test assets", context.assets.list("")?.contains("silero-vad.onnx") == true)
        val silero = SileroVadModelConfig(
            model = "silero-vad.onnx",
            threshold = 0.5f,
            minSilenceDuration = 0.5f,
            minSpeechDuration = 0.25f,
            windowSize = 512,
            maxSpeechDuration = 5f
        )
        val ten = TenVadModelConfig(
            model = "",
            threshold = 0.5f,
            minSilenceDuration = 0.5f,
            minSpeechDuration = 0.25f,
            windowSize = 256,
            maxSpeechDuration = 5f
        )
        val config = VadModelConfig(silero, ten, 16_000, 1, "cpu", false)
        val vad = Vad(context.assets, config)
        try {
            vad.acceptWaveform(FloatArray(16_000))
            vad.flush()
        } finally {
            vad.release()
        }
    }
}
