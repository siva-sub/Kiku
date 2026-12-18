package com.kiku.ml.speech

import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig
import com.k2fsa.sherpa.onnx.WaveReader
import com.kiku.core.Stream
import com.kiku.ml.diarize.SherpaCampPlus
import com.kiku.pipeline.asr.BufferedSpeechWorker
import com.kiku.pipeline.asr.CaptureReadCursor
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.OverlapReplay
import com.kiku.pipeline.asr.RegionalFinals
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.audio.PcmTape
import com.kiku.pipeline.model.KikuCatalogue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.sqrt

/** Report-only CPU benchmark. Only numeric diagnostics leave the private test sandbox. */
@RunWith(AndroidJUnit4::class)
class SpecialistPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = File(root, "measurements.txt")
    private val files = requireNotNull(KikuCatalogue.pack("live-voxnexus-en-zh-int8")).artifacts
        .associate { it.name to File(root, it.name) }

    @Test
    fun bufferedSpeech() = runBlocking {
        assumeTrue("Provide private test fixtures", root.resolve("en.wav").isFile)
        check(files.values.all { it.isFile })
        report.writeText("cpu-only, elapsed millis, process PSS in KiB\n")
        val en = read("en")
        val zh = read("zh")
        val warmup = en + zh
        regional(warmup, ctc = true)
        regional(warmup, ctc = false)
        val start = now()
        val slot = SpecialistModels.recognizer(files)
        val speaker = SherpaCampPlus(root.resolve("speaker.onnx"), "campplus-zh-en-192-53cab20b")
        val vad = SileroVad(root.resolve("vad.onnx"))
        val extra = vad.fork()
        val overlap = SpecialistModels.overlap(files, extra) { error(it) }
        try {
            slot.prepare({}, {})
            speaker.prepare({}, {})
            vad.prepare({}, {})
            extra.prepare({}, {})
            record("lid+vad+cam load_ms=${now() - start}")
            val a = normalized(en)
            val b = normalized(zh)
            val mix = FloatArray(a.size) { a[it] + b[it] }
            val cases = listOf("en" to en, "zh" to zh, "switch" to (a + b),
                "mix" to mix, "mix-repeat" to mix, "en-repeat" to en, "zh-repeat" to zh)
            for ((key, samples) in cases) {
                measure(key, samples, slot, speaker, vad, overlap)
            }
            val tape = mix + FloatArray(32_000) + a + b + 0f
            val serial = backlog(tape, slot, vad, overlap, "serial")
            if (root.resolve("compact.onnx").isFile) {
                val parallel = backlog(tape, slot, vad, overlap, "worker")
                check(serial == parallel) { "Worker changed timed source transcripts" }
                val startCompact = now()
                CompactReplayProbe(root, ::record).use { probe ->
                    record("compact load_ms=${now() - startCompact}")
                    probe.replay(extra).use { compact ->
                        measure("compact-mix", mix, slot, speaker, vad, compact)
                        val regional = mix + FloatArray(32_000) + publicClip("ta") +
                            FloatArray(32_000) + publicClip("ms") + 0f
                        backlog(regional, slot, vad, overlap, "worker-v6", probe.finals)
                        backlog(regional, slot, vad, compact, "compact-v6", probe.finals)
                        record("replays=${probe.retries}")
                        check(probe.retries >= 2)
                    }
                }
            }
        } finally {
            overlap.close()
            extra.close()
            vad.close()
            speaker.close()
            slot.close()
        }
    }

    /** Simulate a clocked input without playing audio or using the microphone. */
    private suspend fun backlog(
        samples: FloatArray, slot: SpecialistAsr, vad: SileroVad, overlap: OverlapReplay,
        key: String, finals: RegionalFinals? = null
    ) = coroutineScope {
        val tape = PcmTape(File.createTempFile("clocked", ".pcm", root))
        val source = ShortArray(samples.size) { (samples[it] * 32768).toInt().coerceIn(-32768, 32767).toShort() }
        val cursor = CaptureReadCursor()
        val lines = mutableListOf<LiveSegment>()
        vad.reset()
        val worker = if (key == "serial") null else BufferedSpeechWorker(this)
        val pass = LivePass("clock", Stream.THEM, slot, vad, silenceTimeoutMs = 750, overlap = overlap,
            worker = worker, regionalFinals = finals)
        pass.begin()
        val start = now()
        val writer = launch(Dispatchers.IO) {
            for (from in source.indices step 320) {
                val end = minOf(from + 320, source.size)
                delay((start + end / 16 - now()).coerceAtLeast(0))
                val frame = source.copyOfRange(from, end)
                check(tape.append(frame) == frame.size * 2L)
            }
        }
        var maxBehind = 0L
        while (true) {
            val stopped = writer.isCompleted
            val available = tape.sampleCount()
            val read = cursor.next(available, terminal = stopped)
            if (read == null) {
                if (stopped) break
                if (worker != null) lines += worker.poll()
                delay(10)
                continue
            }
            maxBehind = maxOf(maxBehind, available - cursor.offset)
            val data = tape.read(read.startSample, read.sampleCount)
            check(data.contentEquals(source.copyOfRange(cursor.offset.toInt(), cursor.offset.toInt() + read.sampleCount)))
            val pcm = FloatArray(data.size) { data[it] / 32768f }
            lines += pass.accept(pcm, read.startSample)
            cursor.advance(read)
        }
        val consumed = now() - start
        lines += pass.finish()
        val nonblank = lines.filter { it.text.isNotBlank() }
        val sources = nonblank.mapNotNull { it.sourceIndex }.distinct()
        val late = nonblank.filter { it.span.endSample > 5 * 16_000L }
        val text = late.joinToString(" ") { it.text }
        val latin = text.any { it.lowercaseChar() in 'a'..'z' }
        val han = text.any { it.code in 0x4E00..0x9FFF }
        val tamil = text.any { it.code in 0x0B80..0x0BFF }
        record("clock=$key read_ms=$consumed samples=${source.size} consumed=${cursor.offset} " +
            "max_queued_ms=${maxBehind / 16} " +
            "wall_ms=${now() - start} tracks=${sources.size} later_lines=${late.size} " +
            "latin=$latin han=$han tamil=$tamil late_tracks=${late.count { it.sourceIndex != null }}")
        check(cursor.offset == source.size.toLong() && sources.size == 2)
        check(nonblank.map { it.span.id }.distinct().size == nonblank.size)
        check(late.isNotEmpty())
        check(tape.delete())
        nonblank.map { Triple(it.span, it.text, it.sourceIndex) }
    }

    private suspend fun measure(
        key: String, samples: FloatArray, slot: SpecialistAsr, speaker: SherpaCampPlus,
        vad: SileroVad, overlap: OverlapReplay
    ) {
        val start = now()
        var firstMs = -1L
        var firstSamples = 0
        var offset = 0
        vad.reset()
        val pass = LivePass("probe", Stream.THEM, slot, vad, { _, _, text ->
            if (firstMs < 0 && text.isNotBlank()) {
                firstMs = now() - start
                firstSamples = offset
            }
        }, overlap = overlap)
        pass.begin()
        val lines = mutableListOf<LiveSegment>()
        while (offset < samples.size) {
            val from = offset
            offset = minOf(offset + 4096, samples.size)
            lines += pass.accept(samples.copyOfRange(from, offset), from.toLong())
        }
        lines += pass.finish()
        val decoded = now()
        val usable = lines.mapNotNull { it.voicedAudio }.filter { it.size >= 24_000 }
        for (voice in usable) check(speaker.embed(voice).size == 192)
        val nonblank = lines.count { it.text.isNotBlank() }
        val tracks = lines.mapNotNull { it.sourceIndex }.distinct().size
        val uncertain = lines.count { it.unresolvedOverlap }
        val latin = lines.count { line -> line.text.any { it.lowercaseChar() in 'a'..'z' } }
        val han = lines.count { line -> line.text.any { it.code in 0x4E00..0x9FFF } }
        record("$key audio_ms=${samples.size / 16} first_after_ms=${firstSamples / 16} " +
            "latin_lines=$latin han_lines=$han " +
            "partial_compute_ms=$firstMs asr_ms=${decoded - start} total_ms=${now() - start} " +
            "nonblank=$nonblank tracks=$tracks unresolved=$uncertain prints=${usable.size}")
        assertTrue(nonblank > 0)
    }

    private fun regional(samples: FloatArray, ctc: Boolean) {
        val name = if (ctc) "ctc" else "transducer"
        val start = now()
        val config = OnlineModelConfig(numThreads = 1, tokens = files.getValue("sg-tokens.txt").path)
        if (ctc) {
            config.zipformer2Ctc = OnlineZipformer2CtcModelConfig(model = root.resolve("ctc.onnx").path)
        } else {
            config.transducer = OnlineTransducerModelConfig(
                encoder = files.getValue("sg-encoder.onnx").path,
                decoder = files.getValue("sg-decoder.onnx").path,
                joiner = files.getValue("sg-joiner.onnx").path
            )
        }
        val model = OnlineRecognizer(null, OnlineRecognizerConfig(modelConfig = config))
        try {
            record("$name load_ms=${now() - start}")
            repeat(3) { index ->
                val begin = now()
                val stream = model.createStream()
                try {
                    stream.acceptWaveform(samples, 16_000)
                    stream.acceptWaveform(FloatArray(10_560), 16_000)
                    stream.inputFinished()
                    while (model.isReady(stream)) model.decode(stream)
                    check(model.getResult(stream).text.isNotBlank())
                    record("$name run=$index audio_ms=${samples.size / 16} total_ms=${now() - begin}")
                } finally { stream.release() }
            }
        } finally { model.release() }
    }

    private fun publicClip(language: String): FloatArray {
        val clip = WaveReader.readWave(root.resolve("$language.wav").path)
        check(clip.sampleRate == 16_000)
        return clip.samples
    }

    private fun read(language: String): FloatArray {
        val wave = WaveReader.readWave(root.resolve("$language.wav").path)
        require(wave.sampleRate == 16_000 && wave.samples.size >= 80000)
        return wave.samples.copyOf(80000)
    }

    private fun normalized(input: FloatArray): FloatArray {
        val samples = input.copyOfRange(32_000, 80_000)
        val norm = sqrt(samples.sumOf { it.toDouble() * it } / samples.size)
        return FloatArray(samples.size) { (0.05 * samples[it] / norm).toFloat() }
    }

    private fun record(line: String) = report.appendText("$line pss=${Debug.getPss()}\n")
    private fun now() = SystemClock.elapsedRealtime()
}
