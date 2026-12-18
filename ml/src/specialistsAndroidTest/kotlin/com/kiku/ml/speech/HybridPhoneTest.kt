package com.kiku.ml.speech

import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import com.kiku.core.Stream
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.RegionalFinals
import com.kiku.pipeline.asr.SelectiveVerifier
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.SpokenLanguageId
import com.kiku.pipeline.model.KikuCatalogue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.sqrt

/** Public controls only. No transcripts, scores per word, audio or identities in the measurements. */
@RunWith(AndroidJUnit4::class)
class HybridPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")
    private var checks = 0
    private var corrections = 0
    private var modelTime = 0L

    private fun verifier() = SelectiveVerifier({
        val start = now()
        val engine = AmberLanguageId(root.resolve("ambernet.onnx"), root.resolve("ambernet.json"))
        report.appendText("AmberNet loaded_ms=${now() - start}\n")
        object : SpokenLanguageId by engine {
            override fun scores(samples: FloatArray): Map<String, Double> {
                checks++
                val begin = now()
                return engine.scores(samples).also { modelTime += now() - begin }
            }
        }
    }, { error(it) })

    @Test
    fun bufferedVerification() = runBlocking {
        assumeTrue("Provide public hybrid fixtures", root.resolve("cv-zh.wav").isFile)
        val pack = requireNotNull(KikuCatalogue.pack("live-voxnexus-en-zh-int8"))
        val files = pack.artifacts.associate { it.name to root.resolve(it.name) }
        val slot = SpecialistModels.recognizer(files)
        val vad = SileroVad(root.resolve("vad.onnx"))
        val extra = vad.fork()
        val verifier = verifier()
        val offline = SherpaOfflineAsr(SherpaOfflineAsr.REQUIRED_FILES.associateWith { key ->
            root.resolve("offline-$key." + if (key == "tokens") "txt" else "int8.onnx")
        }, modelType = "", numThreads = 1)
        val finals = RegionalFinals({ samples ->
            if (corrections++ == 0) offline.prepare({}, {})
            offline.transcribe(samples, null)
        }, { error(it) }, verifier)
        report.writeText("Selective FP32 verification. CPU, milliseconds and process PSS KiB.\n")
        try {
            slot.prepare({}, {})
            vad.prepare({}, {})
            extra.prepare({}, {})
            SpecialistModels.overlap(files, extra, retryNearMiss = true) { error(it) }.use { replay ->
                for (key in listOf("ta", "cv-zh", "sg-zh", "cv-en", "ms")) {
                    measure(key, read(key), slot, vad, replay, finals)
                }
                check(checks > 0 && corrections >= 2)
                val en = normalized(read("en"))
                val zh = normalized(read("zh"))
                val switch = measure("handoff", en + zh, slot, vad, replay, finals)
                check(switch.none { it.sourceIndex != null })
                for (db in listOf(0, -6)) {
                    val gain = Math.pow(10.0, db / 20.0).toFloat()
                    val audio = FloatArray(en.size) { en[it] * gain + zh[it] }
                    val peak = audio.maxOf { abs(it) }
                    val mix = FloatArray(audio.size) { audio[it] * .8f / peak }
                    val lines = measure("mix$db", mix, slot, vad, replay, finals)
                    check(lines.mapNotNull { it.sourceIndex }.toSet() == setOf(0, 1))
                }
            }
        } finally {
            verifier.close()
            offline.close()
            extra.close()
            vad.close()
            slot.close()
        }
    }

    private suspend fun measure(
        key: String, audio: FloatArray, slot: SpecialistAsr, vad: SileroVad, replay: OverlapReplay, finals: RegionalFinals
    ) = coroutineScope {
        val start = now()
        val before = checks
        val oldTime = modelTime
        val oldCorrections = corrections
        vad.reset()
        val pass = LivePass(key, Stream.THEM, slot, vad, overlap = replay,
            worker = BufferedSpeechWorker(this), regionalFinals = finals)
        pass.begin()
        val lines = mutableListOf<LiveSegment>()
        for (i in audio.indices step 4096) {
            lines += pass.accept(audio.copyOfRange(i, minOf(i + 4096, audio.size)), i.toLong())
        }
        lines += pass.finish()
        val tracks = lines.mapNotNull { it.sourceIndex }.distinct().size
        val nonblank = lines.count { it.text.isNotBlank() }
        report.appendText("$key input_ms=${audio.size / 16} wall_ms=${now() - start} checks=${checks - before} " +
            "verify_ms=${modelTime - oldTime} v6=${corrections - oldCorrections} lines=$nonblank tracks=$tracks " +
            "unresolved=${lines.count { it.unresolvedOverlap }} pss=${Debug.getPss()}\n")
        check(nonblank > 0 && lines.map { it.span.id }.distinct().size == lines.size)
        check(lines.all { it.span.startSample >= 0 && it.span.endSample <= audio.size })
        lines
    }

    private fun read(key: String) = WaveReader.readWave(root.resolve("$key.wav").path).also {
        check(it.sampleRate == 16_000)
    }.samples

    private fun normalized(audio: FloatArray): FloatArray {
        val x = audio.copyOfRange(32000, 80000)
        val rms = sqrt(x.sumOf { it.toDouble() * it } / x.size)
        return FloatArray(x.size) { (0.05 * x[it] / rms).toFloat() }
    }

    private fun now() = SystemClock.elapsedRealtime()
}
