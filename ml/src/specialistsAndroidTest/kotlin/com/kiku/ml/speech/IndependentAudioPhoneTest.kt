package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.InterpreterApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** One fresh install per model. No ASR, VAD or transcript input. Emits only aggregate metrics. */
@RunWith(AndroidJUnit4::class)
class IndependentAudioPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")

    @Test
    fun isolatedClassifier() {
        val events = root.resolve("aed.tsv").exists()
        val emotions = root.resolve("ser.tsv").exists()
        assumeTrue("Use isolated --ser or --aed fixtures", events || emotions)
        check(events != emotions && !root.resolve("tokens.txt").exists())
        report.writeText("CPU one thread, 16k mono; no transcription or network\n")
        val start = SystemClock.elapsedRealtime()
        if (events) measureEvents(start) else measureEmotions(start)
    }

    private fun measureEvents(start: Long) {
        val options = InterpreterApi.Options().setNumThreads(1)
        InterpreterApi.create(root.resolve("yamnet.tflite"), options).use { model ->
            model.allocateTensors()
            report.appendText("yamnet load_ms=${SystemClock.elapsedRealtime() - start}\n")
            val input = ByteBuffer.allocateDirect(15600 * 4).order(ByteOrder.nativeOrder())
            for (name in listOf("aed", "whisper")) {
                val scores = runSamples(name) { pcm ->
                    check(pcm.size == 15600)
                    input.rewind()
                    input.asFloatBuffer().put(pcm)
                    val output = arrayOf(FloatArray(521))
                    model.run(input, output)
                    output[0]
                }
                for ((label, rows) in scores.groupBy { it.first }) {
                    val index = if (label != 0) label else if (name == "aed") 13 else 12
                    val low = rows.count { it.second[index] >= 0.1f }
                    val high = rows.count { it.second[index] >= 0.5f }
                    val whisper = rows.count { it.second[12] >= 0.1f }
                    report.appendText("$name ref=$label n=${rows.size} class=$index low=$low high=$high " +
                        "whisper_low=$whisper\n")
                }
            }
        }
    }

    private fun classify(output: OnnxTensor, head: FloatArray?): FloatArray {
        val values = output.floatBuffer
        if (head == null) return FloatArray(6).also { check(values.remaining() == 6); values.get(it) }
        val dim = 768
        val classes = 9
        val frames = values.remaining() / dim
        check(frames > 0 && values.remaining() == frames * dim && head.size == classes * (dim + 1))
        val pooled = FloatArray(dim)
        repeat(frames) { for (i in pooled.indices) pooled[i] += values.get() }
        return FloatArray(classes) { label ->
            var logit = head[classes * dim + label]
            for (i in pooled.indices) logit += head[label * dim + i] * (pooled[i] / frames)
            logit
        }
    }

    private fun measureEmotions(start: Long) {
        val head = root.resolve("head.f32").takeIf { it.isFile }?.readBytes()?.let { bytes ->
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            FloatArray(buffer.remaining()).also { buffer.get(it) }
        }
        val env = OrtEnvironment.getEnvironment()
        val session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            env.createSession(root.resolve("ser.onnx").absolutePath, options)
        }
        session.use { model ->
            report.appendText("ser load_ms=${SystemClock.elapsedRealtime() - start}\n")
            val scores = runSamples("ser") { pcm ->
                val shape = longArrayOf(1L, pcm.size.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm), shape).use { input ->
                    model.run(mapOf(model.inputNames.single() to input)).use { output ->
                        classify(output[0] as OnnxTensor, head)
                    }
                }
            }
            for ((label, rows) in scores.groupBy { it.first }) {
                val predicted = rows.map { (_, logits) -> logits.indices.maxBy { logits[it] } }.groupingBy { it }
                report.appendText("ser ref=$label n=${rows.size} predicted=${predicted.eachCount()}\n")
            }
        }
    }

    private fun runSamples(name: String, infer: (FloatArray) -> FloatArray): List<Pair<Int, FloatArray>> {
        val labels = root.resolve("$name.tsv").readLines().map(String::toInt)
        val times = mutableListOf<Long>()
        var samples = 0L
        val scores = labels.mapIndexed { index, label ->
            val data = root.resolve("$name-$index.f32").readBytes()
            val pcm = FloatArray(data.size / 4)
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(pcm)
            samples += pcm.size
            val start = SystemClock.elapsedRealtimeNanos()
            val output = infer(pcm)
            times += SystemClock.elapsedRealtimeNanos() - start
            check(output.all { it.isFinite() })
            label to output
        }
        times.sort()
        report.appendText("$name n=${times.size} samples=$samples infer_ms=${times.sum() / 1e6} " +
            "p50_ms=${times[(times.size - 1) / 2] / 1e6} p95_ms=${times[(95 * times.size - 1) / 100] / 1e6} " +
            "pss_kib=${Debug.getPss()}\n")
        return scores
    }
}
