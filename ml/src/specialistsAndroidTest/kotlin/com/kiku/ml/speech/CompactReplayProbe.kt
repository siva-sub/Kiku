package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.SystemClock
import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.RegionalFinals
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs

/** Benchmark only: same Pyannote detector, but a small, full-band two-track model. */
internal class CompactReplayProbe(private val root: File, private val record: (String) -> Unit) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val model = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        env.createSession(root.resolve("compact.onnx").path, options)
    }
    private val decoder = SherpaOfflineAsr(SherpaOfflineAsr.REQUIRED_FILES.associateWith { name ->
        root.resolve("offline-$name." + if (name == "tokens") "txt" else "int8.onnx")
    }, modelType = "", numThreads = 1)
    private var ready = false
    var retries = 0
        private set

    val finals = RegionalFinals({ audio ->
        val start = now()
        if (!ready) {
            decoder.prepare({}, {})
            ready = true
            record("offline load_ms=${now() - start}")
        }
        val begin = now()
        val result = decoder.transcribe(audio, null)
        retries++
        record("offline audio_ms=${audio.size / 16} ms=${now() - begin} empty=${result.isBlank()}")
        result
    }, { error(it) })

    fun replay(vad: SileroVad): OverlapReplay {
        val detector = OverlapDetector(root.resolve("overlap.onnx"))
        return OverlapReplay(detector::classify, ::split, { vad.apply { reset() } },
            warn = { error(it) }, release = detector::close)
    }

    fun split(samples: FloatArray): List<FloatArray> {
        val start = now()
        require(samples.size in 1..192_000)
        // Align only the inference input to the convolution stride; never append to the meeting clock.
        val length = (samples.size + 15) / 16 * 16
        val shape = longArrayOf(1, length.toLong())
        val pcm = FloatBuffer.wrap(samples.copyOf(length))
        val pair = OnnxTensor.createTensor(env, pcm, shape).use { tensor ->
            model.run(mapOf("mixture" to tensor)).use { outputs ->
                val value = outputs[0] as OnnxTensor
                check(value.info.shape.contentEquals(longArrayOf(1, 2, length.toLong())))
                val data = value.floatBuffer
                List(2) { n -> FloatArray(samples.size) { data[n * length + it] } }
            }
        }
        val peak = pair.maxOf { it.maxOf { x -> abs(x) } }
        check(peak.isFinite() && peak > 0f)
        for (track in pair) for (i in track.indices) track[i] = track[i] / peak * 0.8f
        record("compact audio_ms=${samples.size / 16} split_ms=${now() - start}")
        return pair
    }

    private fun now() = SystemClock.elapsedRealtime()

    override fun close() {
        try { decoder.close() } finally { model.close() }
    }
}
