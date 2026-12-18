package com.kiku.ml.speech

import android.icu.lang.UCharacter
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.asr.AsrSlot
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Public English finals only. Serial instrumentation worker, one CPU thread and one loaded model. */
@RunWith(AndroidJUnit4::class)
class KrokoPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")

    private data class Clip(val index: Int, val source: String, val samples: Int, val spans: Int, val ref: List<String>)

    @Test
    fun matchedEnglishFinals() = runBlocking {
        val manifest = root.resolve("english.tsv")
        assumeTrue("Use the isolated --kroko fixture runner", manifest.isFile)
        val clips = manifest.readLines().mapIndexed { index, line ->
            val (source, samples, spans, words) = line.split('\t')
            Clip(index, source, samples.toInt(), spans.toInt(), words.split(' ').filter { it.isNotEmpty() })
        }
        check(clips.size == 100 && clips.sumOf { it.ref.size } == 1007 && clips.sumOf { it.spans } == 97)
        check(units("ＤＯＮ’Ｔ, Stop!") == listOf("dont", "stop"))
        check(distance(listOf("one", "two"), emptyList()) == 2)
        report.writeText("cpu threads=1; host VAD; aggregate normalized word edits\n")
        for (arm in listOf("kroko", "scicom", "vox")) {
            val started = SystemClock.elapsedRealtime()
            val slot = decoder(arm)
            try {
                slot.prepare({}, {})
                report.appendText("$arm load_ms=${SystemClock.elapsedRealtime() - started}\n")
                for ((source, subset) in clips.groupBy { it.source }) {
                    measure(slot, arm, source, subset)
                }
            } finally {
                slot.close()
            }
        }
    }

    private fun decoder(arm: String): AsrSlot {
        val prefix = if (arm == "vox") "en" else arm
        val files = SherpaOfflineAsr.REQUIRED_FILES.associateWith { key ->
            val extension = when {
                key == "tokens" -> "txt"
                arm == "scicom" -> "int8.onnx"
                else -> "onnx"
            }
            root.resolve("$prefix-$key.$extension")
        }
        return if (arm == "vox") {
            SherpaStreamingAsr(files, modelType = "", numThreads = 1,
                decodingMethod = "modified_beam_search", tailSamples = 24_000)
        } else {
            SherpaOfflineAsr(files, modelType = "", numThreads = 1,
                decodingMethod = if (arm == "kroko") "modified_beam_search" else "greedy_search")
        }
    }

    private suspend fun measure(slot: AsrSlot, arm: String, source: String, clips: List<Clip>) {
        val times = mutableListOf<Long>()
        var nonblank = 0
        var edits = 0
        var samples = 0
        for (clip in clips) {
            val pieces = mutableListOf<String>()
            repeat(clip.spans) { part ->
                val bytes = root.resolve("span-${clip.index}-$part.f32").readBytes()
                check(bytes.size in 4..(192_000 * 4) && bytes.size % 4 == 0)
                val pcm = FloatArray(bytes.size / 4)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(pcm)
                samples += pcm.size
                val start = SystemClock.elapsedRealtimeNanos()
                val text = slot.transcribe(pcm, null)
                times += SystemClock.elapsedRealtimeNanos() - start
                pieces += text
            }
            val hypothesis = units(pieces.joinToString(" "))
            if (hypothesis.isNotEmpty()) nonblank++
            edits += distance(clip.ref, hypothesis)
        }
        check(clips.size == 50 && nonblank > 0)
        times.sort()
        report.appendText("$arm $source clips=${clips.size} spans=${times.size} nonblank=$nonblank " +
            "words=${clips.sumOf { it.ref.size }} edits=$edits audio_samples=${clips.sumOf { it.samples }} " +
            "span_samples=$samples decode_ms=${times.sum() / 1e6} p50_ms=${times[(times.size - 1) / 2] / 1e6} " +
            "p95_ms=${times[(95 * times.size - 1) / 100] / 1e6} pss_kib=${Debug.getPss()}\n")
    }

    // Match benchmark_hf_sea.units for English. No reference or recognized words leave the sandbox.
    private fun units(text: String): List<String> =
        UCharacter.foldCase(Normalizer.normalize(text, Normalizer.Form.NFKC), true)
            .replace(Regex("(?<=\\p{L})['’](?=\\p{L})"), "")
            .split(Regex("[\\p{P}\\p{S}\\s]+"))
            .filter { it.isNotEmpty() }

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
