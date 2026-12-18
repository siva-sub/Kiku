package com.kiku.ml.speech

import android.icu.lang.UCharacter
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Aggregate only. Matched public VAD cuts, never phone audio. */
@RunWith(AndroidJUnit4::class)
class SenseVoicePhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")
    private data class Clip(
        val index: Int, val name: String, val lang: String, val samples: Long, val count: Int, val ref: List<String>
    )

    @Test
    fun matchedFinalsWithMetadata() {
        val manifest = root.resolve("sense.tsv")
        assumeTrue("Use the isolated --sensevoice fixtures", manifest.isFile)
        val groups = manifest.readLines().mapIndexed { index, line ->
            val (source, lang, samples, spans, words) = line.split('\t')
            Clip(index, source, lang, samples.toLong(), spans.toInt(), words.split(' ').filter { it.isNotEmpty() })
        }.groupBy { it.name }
        check(groups.size == 7 && groups.getValue("ami").single().ref.size == 798)
        report.writeText("sensevoice auto, ITN on, CPU 1 thread; pre-cut spans\n")
        val start = SystemClock.elapsedRealtime()
        val model = OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(
                model = root.resolve("model.int8.onnx").absolutePath, language = "auto",
                useInverseTextNormalization = true
            ),
            tokens = root.resolve("tokens.txt").absolutePath, numThreads = 1, provider = "cpu",
            debug = false, modelingUnit = ""
        )
        val asr = OfflineRecognizer(null, OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0f),
            modelConfig = model, decodingMethod = "greedy_search"
        ))
        try {
            report.appendText("load_ms=${SystemClock.elapsedRealtime() - start}\n")
            if (root.resolve("zh-tokens.txt").isFile) mandarin(asr, groups.values)
            else groups.forEach { (name, clips) -> measure(asr, name, clips) }
        } finally {
            asr.release()
        }
    }

    /** Same spans, same CPU, same normalizer. Compare Vox, SenseVoice, and fall back on non-Mandarin. */
    private fun mandarin(asr: OfflineRecognizer, groups: Collection<List<Clip>>) = runBlocking {
        val first = SystemClock.elapsedRealtime()
        val files = SherpaStreamingAsr.REQUIRED_FILES.associateWith { key ->
            val ext = if (key == "tokens") "txt" else "onnx"
            root.resolve("zh-$key.$ext")
        }
        val vox = SherpaStreamingAsr(files, "Vox ZH", modelType = "", numThreads = 1,
            decodingMethod = "modified_beam_search", blankPenalty = 0.6f, tailSamples = 24_000)
        try {
            vox.prepare({}, {})
            report.appendText("vox_load_ms=${SystemClock.elapsedRealtime() - first}\n")
            for (clips in groups.filter { it.first().lang == "zh" }) {
                val errors = IntArray(3)
                var fallback = 0
                var elapsed = 0L
                var sense = 0L
                for (clip in clips) {
                    val transcripts = List(3) { mutableListOf<String>() }
                    repeat(clip.count) { part ->
                        val pcm = read(clip, part)
                        val before = SystemClock.elapsedRealtimeNanos()
                        vox.startStream()
                        vox.accept(pcm)
                        val draft = vox.finishSegment()
                        val done = SystemClock.elapsedRealtimeNanos()
                        elapsed += done - before
                        val stream = asr.createStream()
                        val result = try {
                            stream.acceptWaveform(pcm, 16000)
                            asr.decode(stream)
                            asr.getResult(stream)
                        } finally {
                            stream.release()
                        }
                        sense += SystemClock.elapsedRealtimeNanos() - done
                        val guard = result.lang.removeSurrounding("<|", "|>") == "zh" && result.text.isNotBlank()
                        if (!guard) fallback++
                        transcripts[0] += draft
                        transcripts[1] += result.text
                        transcripts[2] += if (guard) result.text else draft
                    }
                    transcripts.forEachIndexed { index, words ->
                        errors[index] += distance(clip.ref, units(words.joinToString(" "), "zh", false))
                    }
                }
                report.appendText("matched ${clips.first().name} ref=${clips.sumOf { it.ref.size }} " +
                    "vox=${errors[0]} sense=${errors[1]} guarded=${errors[2]} fallback=$fallback " +
                    "vox_ms=${elapsed / 1e6} sense_ms=${sense / 1e6} pss_kib=${Debug.getPss()}\n")
            }
        } finally {
            vox.close()
        }
    }

    private fun read(clip: Clip, part: Int): FloatArray {
        val bytes = root.resolve("sense-${clip.index}-$part.f32").readBytes()
        val pcm = FloatArray(bytes.size / 4)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(pcm)
        return pcm
    }

    private fun measure(asr: OfflineRecognizer, name: String, clips: List<Clip>) {
        val times = mutableListOf<Long>()
        val labels = mutableListOf<String>()
        var edits = 0
        var timed = 0
        for (clip in clips) {
            val words = (0 until clip.count).map { part ->
                val pcm = read(clip, part)
                val start = SystemClock.elapsedRealtimeNanos()
                val stream = asr.createStream()
                val result = try {
                    stream.acceptWaveform(pcm, 16000)
                    asr.decode(stream)
                    asr.getResult(stream)
                } finally {
                    stream.release()
                }
                times += SystemClock.elapsedRealtimeNanos() - start
                if (result.timestamps.isNotEmpty()) timed++
                for (label in listOf(result.lang, result.emotion, result.event)) {
                    labels += label.removeSurrounding("<|", "|>").takeIf { it.matches(Regex("[a-zA-Z_]{1,25}")) }
                        ?: "missing"
                }
                result.text
            }
            edits += distance(clip.ref, units(words.joinToString(" "), clip.lang, name == "ami"))
        }
        times.sort()
        val summary = labels.groupingBy { it }.eachCount()
        report.appendText("$name clips=${clips.size} spans=${times.size} timed=$timed " +
            "ref=${clips.sumOf { it.ref.size }} edits=$edits samples=${clips.sumOf { it.samples }} " +
            "decode_ms=${times.sum() / 1e6} p50_ms=${times[(times.size - 1) / 2] / 1e6} " +
            "p95_ms=${times[(95 * times.size - 1) / 100] / 1e6} pss_kib=${Debug.getPss()} $summary\n")
        check("missing" !in summary)
    }

    private fun units(text: String, lang: String, meeting: Boolean): List<String> {
        val folded = UCharacter.foldCase(Normalizer.normalize(text, Normalizer.Form.NFKC), true)
        val words = if (meeting) folded.replace(Regex("\\p{P}"), "").split(Regex("\\s+"))
        else folded.replace(Regex("(?<=\\p{L})['’](?=\\p{L})"), "").split(Regex("[\\p{P}\\p{S}\\s]+"))
        if (lang != "zh") return words.filter { it.isNotEmpty() }
        return words.joinToString("").codePoints().toArray().map { String(Character.toChars(it)) }
    }

    private fun distance(ref: List<String>, hyp: List<String>): Int {
        var prev = IntArray(hyp.size + 1) { it }
        ref.forEachIndexed { i, word ->
            val row = IntArray(prev.size)
            row[0] = i + 1
            hyp.forEachIndexed { j, token ->
                row[j + 1] = minOf(row[j] + 1, prev[j + 1] + 1, prev[j] + if (word == token) 0 else 1)
            }
            prev = row
        }
        return prev.last()
    }
}
