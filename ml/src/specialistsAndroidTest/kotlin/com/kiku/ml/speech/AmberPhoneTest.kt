package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Isolated CPU comparison, not a production language selection policy. */
@RunWith(AndroidJUnit4::class)
class AmberPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")
    private val environment = OrtEnvironment.getEnvironment()

    @Test
    fun mobileLanguageWindows() {
        assumeTrue("Provide public fixtures", root.resolve("ambernet.onnx").isFile)
        val clips = listOf("en", "zh", "ta", "ms").associateWith { lang ->
            val clip = WaveReader.readWave(root.resolve("$lang.wav").path)
            check(clip.sampleRate == 16_000 && clip.samples.size >= 32_000)
            clip.samples
        }
        val labels = JSONObject(root.resolve("config.json").readText()).getJSONArray("labels")
        val codes = List(107) { labels.getString(it) }
        report.writeText("CPU-only, elapsed milliseconds, sampled process PSS in KiB\n")
        val start = now()
        EcapaLanguageId(root.resolve("ecapa.int8pc.onnx"), root.resolve("labels.txt")).use { lid ->
            measure("ecapa", now() - start, clips) { lid.scores(it) }
        }
        for (name in listOf("ambernet_w8", "ambernet")) {
            val begin = now()
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(1)
                environment.createSession(root.resolve("$name.onnx").path, options).use { model ->
                    measure(name, now() - begin, clips) { scores(model, it, codes) }
                }
            }
        }
    }

    private fun scores(model: OrtSession, pcm: FloatArray, codes: List<String>): Map<String, Double> {
        val length = pcm.size.toLong()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(pcm), longArrayOf(1, length)).use { audio ->
            OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(length)), longArrayOf(1)).use { size ->
                model.run(mapOf("audio" to audio, "audio_len" to size)).use { output ->
                    val logits = (output[0] as OnnxTensor).floatBuffer
                    check(logits.remaining() == codes.size)
                    return codes.associateWith { logits.get().toDouble().also { check(it.isFinite()) } }
                }
            }
        }
    }

    private fun measure(
        name: String, load: Long, clips: Map<String, FloatArray>, score: (FloatArray) -> Map<String, Double>
    ) {
        report.appendText("$name load_ms=$load pss=${Debug.getPss()}\n")
        score(clips.values.first().copyOf(24_000))
        for (size in listOf(24_000, 32_000)) {
            val times = mutableListOf<Long>()
            val predictions = mutableListOf<String>()
            repeat(3) { trial ->
                for ((lang, pcm) in clips) {
                    val window = pcm.copyOf(size)
                    val start = now()
                    val scores = score(window)
                    times += now() - start
                    val top = scores.entries.sortedByDescending { it.value }
                    val accepted = top[0].value - top[1].value >= 2.9 && top[0].key in setOf("en", "zh")
                    if (trial == 0) predictions += "$lang:${top[0].key}:$accepted"
                }
            }
            times.sort()
            val median = (times[5] + times[6]) / 2.0
            report.appendText("$name ms=${size / 16} median=$median min=${times.first()} max=${times.last()} " +
                "pss=${Debug.getPss()} $predictions\n")
        }
    }

    private fun now() = SystemClock.elapsedRealtime()
}
