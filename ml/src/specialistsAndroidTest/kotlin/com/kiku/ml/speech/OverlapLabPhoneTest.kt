package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.WaveReader
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** Report-only comparison. No audio output, identification, display or live app model replacement. */
@RunWith(AndroidJUnit4::class)
class OverlapLabPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")
    private val env = OrtEnvironment.getEnvironment()

    @Test
    fun compareGraphs() {
        assumeTrue("Provide pinned public fixtures", root.resolve("moss.onnx").isFile)
        report.writeText("CPU. Milliseconds, PSS KiB, SI-SDRi dB.\n")
        val clean = listOf("en", "zh").map { lang ->
            val wave = WaveReader.readWave(root.resolve("$lang.wav").path)
            check(wave.sampleRate == 16_000 && wave.samples.size >= 80000)
            val x = wave.samples.copyOfRange(32000, 80000)
            val rms = sqrt(x.sumOf { it.toDouble() * it } / x.size)
            FloatArray(x.size) { (0.05 * x[it] / rms).toFloat() }
        }
        val mixtures = listOf(0, -6, 6).map { db ->
            val gain = Math.pow(10.0, db / 20.0).toFloat()
            val x = FloatArray(48000) { gain * clean[0][it] + clean[1][it] }
            val peak = x.maxOf { abs(it) }
            FloatArray(x.size) { x[it] * .8f / peak }
        }
        for (file in listOf("overlap", "segment8")) {
            session(file, 1) { model ->
                val inputs = mixtures + clean + listOf(clean[0] + clean[1])
                for ((index, pcm) in inputs.withIndex()) {
                    val start = now()
                    val decision = segment(model, pcm)
                    record("$file case=$index time=${now() - start} decision=$decision")
                }
            }
        }
        for (file in listOf("speaker", "eres")) speaker(file, clean)
        for (file in listOf("compact", "moss")) {
            session(file, 2) { model ->
                for (i in listOf(0, 1, 0)) {
                    val pcm = mixtures[i]
                    val start = now()
                    val tracks = separate(model, pcm)
                    val elapsed = now() - start
                    fun gain(a: Int, b: Int) = siSdr(clean[a], tracks[b]) - siSdr(clean[a], pcm)
                    val score = maxOf(gain(0, 0) + gain(1, 1), gain(0, 1) + gain(1, 0)) / 2
                    record("$file case=$i time=$elapsed improvement=$score")
                    if (elapsed > 12000) break // Limit thermal exposure on slow hardware.
                }
            }
        }
    }

    private fun session(file: String, threads: Int, run: (OrtSession) -> Unit) {
        val start = now()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            env.createSession(root.resolve("$file.onnx").path, options).use { model ->
                record("$file load=${now() - start}")
                run(model)
            }
        }
    }

    private fun segment(model: OrtSession, pcm: FloatArray): String {
        val shape = longArrayOf(1, 1, pcm.size.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm), shape).use { x ->
            model.run(mapOf(model.inputNames.single() to x)).use { result ->
                val values = (result[0] as OnnxTensor).floatBuffer
                val scores = FloatArray(values.remaining()).also { values.get(it) }
                check(scores.isNotEmpty() && scores.all { it.isFinite() })
                return OverlapDetector.activity(scores).toString()
            }
        }
    }

    private fun separate(model: OrtSession, pcm: FloatArray): List<FloatArray> {
        val shape = longArrayOf(1, pcm.size.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm), shape).use { x ->
            model.run(mapOf(model.inputNames.single() to x)).use { result ->
                val raw = (result[0] as OnnxTensor).floatBuffer
                val second = if (result.size() == 1) raw else (result[1] as OnnxTensor).floatBuffer
                val pair = listOf(raw, second).map { y -> FloatArray(pcm.size).also { y.get(it) } }
                check(!raw.hasRemaining() && !second.hasRemaining())
                val peak = pair.maxOf { it.maxOf { x -> abs(x) } }
                check(peak.isFinite() && peak > 0f)
                for (audio in pair) for (i in audio.indices) audio[i] *= .8f / peak
                return pair
            }
        }
    }

    private fun speaker(file: String, pcm: List<FloatArray>) {
        val start = now()
        val config = SpeakerEmbeddingExtractorConfig(model = root.resolve("$file.onnx").path, numThreads = 1)
        val extractor = SpeakerEmbeddingExtractor(null, config)
        try {
            record("$file load=${now() - start} dim=${extractor.dim()}")
            repeat(2) {
                val begin = now()
                for (audio in pcm) {
                    val stream = extractor.createStream()
                    try {
                        stream.acceptWaveform(audio, 16000)
                        stream.inputFinished()
                        check(extractor.isReady(stream))
                        val vector = extractor.compute(stream)
                        check(vector.size == extractor.dim() && vector.all { it.isFinite() })
                    } finally {
                        stream.release()
                    }
                }
                record("$file pair=${now() - begin}")
            }
        } finally {
            extractor.release()
        }
    }

    private fun record(line: String) = report.appendText("$line pss=${Debug.getPss()}\n")
    private fun now() = SystemClock.elapsedRealtime()

    private fun siSdr(reference: FloatArray, signal: FloatArray): Double {
        val xMean = reference.average()
        val yMean = signal.average()
        var xx = 0.0
        var xy = 0.0
        for (i in reference.indices) {
            val x = reference[i] - xMean
            xx += x * x
            xy += x * (signal[i] - yMean)
        }
        val scale = xy / xx
        var residual = 0.0
        for (i in reference.indices) {
            val error = signal[i] - yMean - scale * (reference[i] - xMean)
            residual += error * error
        }
        return (10 * log10(scale * scale * xx / residual)).also { check(it.isFinite()) }
    }
}
