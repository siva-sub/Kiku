package com.kiku.ml.speech

import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import com.kiku.core.Stream
import com.kiku.ml.diarize.SherpaCampPlus
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.model.KikuCatalogue
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.sqrt

/** Isolated public controls. Report timings and aggregate checks only, never PCM, text or prints. */
@RunWith(AndroidJUnit4::class)
class FastPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")
    private val compact = root.resolve("compact.onnx")

    @Test
    fun fastOverlapAndNativeFallback() = runBlocking {
        assumeTrue("Provide the public W8 fixtures", compact.isFile)
        report.writeText("W8 CPU, elapsed milliseconds and process PSS KiB\n")
        val a = normalized("en")
        val b = normalized("zh")
        val mix = FloatArray(a.size) { a[it] + b[it] }
        FastSeparator(compact).use { fast ->
            for (size in listOf(mix.size, mix.size - 1)) {
                val start = now()
                val tracks = fast.separate(mix.copyOf(size))
                val elapsed = now() - start
                check(tracks.size == 2 && tracks.all { t -> t.size == size && t.all { it in -0.8f..0.8f } })
                val agreement = (0..1).maxOf { i -> minOf(cosine(a, tracks[i]), cosine(b, tracks[1 - i])) }
                record("w8 samples=$size split_ms=$elapsed min_abs_cosine=$agreement")
                check(agreement > 0.95)
            }
        }
        val pack = requireNotNull(KikuCatalogue.pack("live-voxnexus-en-zh-int8"))
        val files = pack.artifacts.associate { it.name to root.resolve(it.name) }
        val slot = SpecialistModels.recognizer(files)
        val speaker = SherpaCampPlus(root.resolve("speaker.onnx"), "campplus-zh-en-192-53cab20b")
        val vad = SileroVad(root.resolve("vad.onnx"))
        val extra = vad.fork()
        try {
            slot.prepare({}, {})
            speaker.prepare({}, {})
            vad.prepare({}, {})
            extra.prepare({}, {})
            // A successful two-source result cannot be a silent fallback in this arm.
            val fastOnly = files - "sepformer_int8.onnx"
            SpecialistModels.overlap(fastOnly, extra, fastModel = compact) { error(it) }.use { replay ->
                measure("fast-first", mix, slot, speaker, vad, replay)
                measure("fast-warm", mix, slot, speaker, vad, replay)
            }
            // Simulate an unreadable fast graph without touching either staged artifact.
            var warnings = 0
            val missing = root.resolve("absent.onnx")
            SpecialistModels.overlap(files, extra, fastModel = missing) { warnings++ }.use { replay ->
                measure("sepformer-retry", mix, slot, speaker, vad, replay)
                check(warnings == 1)
            }
        } finally {
            extra.close()
            vad.close()
            speaker.close()
            slot.close()
        }
    }

    private suspend fun measure(
        key: String, mix: FloatArray, slot: SpecialistAsr, speaker: SherpaCampPlus,
        vad: SileroVad, replay: OverlapReplay
    ) = coroutineScope {
        val start = now()
        vad.reset()
        val pass = LivePass(key, Stream.THEM, slot, vad, overlap = replay, worker = BufferedSpeechWorker(this))
        pass.begin()
        val lines = pass.accept(mix, 0L) + pass.finish()
        val decoded = now()
        val tracks = lines.filter { it.text.isNotBlank() }.mapNotNull { it.sourceIndex }.toSet()
        val usable = lines.mapNotNull { it.voicedAudio }.filter { it.size >= 24_000 }
        for (audio in usable) check(speaker.embed(audio).size == 192)
        record("$key samples=${mix.size} asr_ms=${decoded - start} total_ms=${now() - start} " +
            "tracks=${tracks.size} prints=${usable.size} unresolved=${lines.count { it.unresolvedOverlap }}")
        check(tracks == setOf(0, 1) && usable.size >= 2)
        check(lines.none { it.unresolvedOverlap } && lines.map { it.span.id }.distinct().size == lines.size)
        check(lines.all { it.span.startSample >= 0 && it.span.endSample <= mix.size })
    }

    private fun normalized(key: String): FloatArray {
        val wave = WaveReader.readWave(root.resolve("$key.wav").path)
        check(wave.sampleRate == 16_000 && wave.samples.size >= 80_000)
        val audio = wave.samples.copyOfRange(32_000, 80_000)
        val rms = sqrt(audio.sumOf { it.toDouble() * it } / audio.size)
        return FloatArray(audio.size) { (0.05 * audio[it] / rms).toFloat() }
    }

    private fun cosine(clean: FloatArray, track: FloatArray): Double {
        val dot = track.indices.sumOf { clean[it].toDouble() * track[it] }
        val power = track.indices.sumOf { clean[it].toDouble() * clean[it] }
        return abs(dot) / sqrt(power * track.sumOf { it.toDouble() * it })
    }

    private fun record(line: String) = report.appendText("$line pss=${Debug.getPss()}\n")
    private fun now() = SystemClock.elapsedRealtime()
}
