package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import com.kiku.ml.diarize.SherpaCampPlus
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Two serial Keep passes on the instrumentation thread. No audio, text or embeddings are saved. */
@RunWith(AndroidJUnit4::class)
class HarmoPhoneTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = context.filesDir
    private val report = root.resolve("measurements.txt")

    @Test
    fun keepEachEnrolledSpeaker() = runBlocking {
        val model = root.resolve("harmo.onnx")
        assumeTrue(context.packageName == "com.kiku.ml.specialists.test" && model.isFile)
        report.writeText("HarmoChrono tse_16k int8 CPU threads=2 audio_ms=3000 overlap_db=0 enrol_ms=2000\n")
        val labels = listOf("en", "zh")
        val clips = labels.map {
            val wave = WaveReader.readWave(root.resolve("$it.wav").path)
            check(wave.sampleRate == 16_000 && wave.samples.size >= 80_000)
            wave.samples
        }
        // Match benchmark_hf_overlap.py: disjoint enrolment, equal RMS and 0.8 mixture peak.
        val clean = clips.map { clip ->
            val samples = clip.copyOfRange(32_000, 80_000)
            val rms = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
            check(rms > 0.0)
            FloatArray(samples.size) { (0.05 * samples[it] / rms).toFloat() }
        }
        val mix = FloatArray(clean.first().size) { clean[0][it] + clean[1][it] }
        val gain = 0.8f / mix.maxOf { abs(it) }
        for (i in mix.indices) mix[i] *= gain
        val speaker = SherpaCampPlus(root.resolve("speaker.onnx"), "campplus-zh-en-192-53cab20b")
        val start = now()
        val profiles = try {
            speaker.prepare({}, {})
            clips.map { speaker.embed(it.copyOf(32_000)) }
        } finally {
            speaker.close()
        }
        report.appendText("cam_load_and_pair_ms=${now() - start}\n")
        val load = now()
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            env.createSession(model.absolutePath, options).use { session ->
                report.appendText("harmo_load_ms=${now() - load}\n")
                for (i in labels.indices) {
                    val begin = now()
                    val output = HarmoKeep(env, session).use { it.run(mix, profiles[i]) }
                    val elapsed = now() - begin
                    val baseline = siSdr(clean[i], mix)
                    val score = siSdr(clean[i], output)
                    report.appendText("target=${labels[i]} keep_ms=$elapsed rtf=${elapsed / 3000.0} " +
                        "mix_db=$baseline si_sdr_db=$score si_sdri_db=${score - baseline} pss_kib=${Debug.getPss()}\n")
                }
            }
        }
    }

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

/** One speaker per instance. The large recurrent tensors stay in two alternating native banks. */
private class HarmoKeep(private val env: OrtEnvironment, private val session: OrtSession) : AutoCloseable {
    private val tensors = mutableListOf<OnnxTensor>()

    private fun buffer(count: Int): FloatBuffer =
        ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun tensor(data: FloatBuffer, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, data, shape).also { tensors.add(it) }

    override fun close() = tensors.forEach { it.close() }

    fun run(mix: FloatArray, profile: FloatArray): FloatArray {
        val dsp = HarmoDsp(mix)
        check(dsp.frames == 305)
        val spectra = Array(3) { buffer(642) }
        val ring = spectra.map { tensor(it, 1, 1, 321, 2) }
        val cosines = buffer(20)
        val sines = buffer(20)
        val frequencies = DoubleArray(20) { 10000.0.pow(-it / 20.0) }
        val delta = buffer(642)
        val logits = buffer(1)
        val inputs = mutableMapOf(
            "e_spk" to tensor(FloatBuffer.wrap(profile), 1, 192),
            "mode" to tensor(FloatBuffer.wrap(floatArrayOf(1f)), 1),
            "rope_cos" to tensor(cosines, 1, 20),
            "rope_sin" to tensor(sines, 1, 20)
        )
        val outputs = mutableMapOf(
            "delta_ri" to tensor(delta, 1, 1, 321, 2),
            "tsad_logits" to tensor(logits, 1, 1)
        )
        val states = session.inputInfo.filterKeys { "out_$it" in session.outputNames }
        check(states.size == 18)
        // Direct buffers start at zero, including initial state and the first two apply spectra.
        val banks = Array(2) {
            states.mapValues { (_, node) ->
                val info = node.info as TensorInfo
                tensor(buffer(info.numElements.toInt()), *info.shape)
            }
        }
        val feeds = Array(2) { inputs.toMutableMap().apply { putAll(banks[it]) } }
        val pinned = Array(2) { outputs + banks[1 - it].mapKeys { entry -> "out_${entry.key}" } }
        val bins = FloatArray(642)
        for (t in 0 until dsp.frames) {
            dsp.spectrum(t, bins)
            spectra[t % 3].apply { rewind(); put(bins) }
            val feed = feeds[t % 2]
            feed["x_in_ri"] = ring[t % 3]
            feed["x_apply_ri"] = ring[(t + 1) % 3]
            for (j in frequencies.indices) {
                val angle = (t * frequencies[j]) % (2 * PI)
                cosines.put(j, cos(angle).toFloat())
                sines.put(j, sin(angle).toFloat())
            }
            // Closing a Result does not close caller-owned pinned outputs.
            session.run(feed, pinned[t % 2]).close()
            check(logits[0].isFinite()) // TSAD is not a gate.
            delta.rewind()
            delta.get(bins)
            check(bins.all { it.isFinite() })
            if (t >= 2) dsp.applyDelta(t, bins)
        }
        return dsp.finish()
    }
}
