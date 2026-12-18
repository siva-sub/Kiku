package com.kiku.ml.speech

import android.icu.lang.UCharacter
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Public offline finals, one serial instrumentation worker and one CPU inference thread. */
@RunWith(AndroidJUnit4::class)
class TeacherPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val report = root.resolve("measurements.txt")

    private data class Clip(
        val index: Int,
        val source: String,
        val lang: String,
        val samples: Int,
        val spans: Int,
        val ref: List<String>
    )

    @Test
    fun matchedSeaFinals() = runBlocking {
        val manifest = root.resolve("teacher.tsv")
        assumeTrue("Use the isolated teacher probe", manifest.isFile)
        val clips = manifest.readLines().mapIndexed { index, line ->
            val (source, lang, samples, spans, words) = line.split('\t')
            Clip(index, source, lang, samples.toInt(), spans.toInt(), words.split(' ').filter { it.isNotEmpty() })
        }
        check(clips.size == 300 && clips.sumOf { it.spans } == 303 && clips.count { it.spans == 0 } == 10)
        val totals = clips.groupBy { it.lang }.mapValues { (_, group) -> group.sumOf { it.ref.size } }
        check(totals == mapOf("en" to 1007, "zh" to 1312, "ta" to 323, "ms" to 934))
        check(units("ＤＯＮ’Ｔ, Stop!", "en") == listOf("dont", "stop"))
        check(units("你好，世界", "zh") == listOf("你", "好", "世", "界"))
        check(units("வணக்கம்!", "ta") == listOf("வணக்கம்"))
        check(distance(listOf("one", "two"), emptyList()) == 2)
        report.writeText("teacher offline greedy, CPU threads=1, host VAD\n")
        val files = SherpaOfflineAsr.REQUIRED_FILES.associateWith { key ->
            val suffix = if (key == "tokens") "txt" else "onnx"
            root.resolve("teacher-$key.$suffix")
        }
        val start = SystemClock.elapsedRealtime()
        val model = SherpaOfflineAsr(files, modelType = "", numThreads = 1)
        try {
            model.prepare({}, {})
            report.appendText("load_ms=${SystemClock.elapsedRealtime() - start}\n")
            for ((source, rows) in clips.groupBy { it.source }) {
                measure(model, source, rows)
            }
        } finally {
            model.close()
        }
    }

    private suspend fun measure(model: SherpaOfflineAsr, source: String, rows: List<Clip>) {
        val times = mutableListOf<Long>()
        var nonblank = 0
        var edits = 0
        var samples = 0
        for (clip in rows) {
            val pieces = mutableListOf<String>()
            repeat(clip.spans) { part ->
                val bytes = root.resolve("teacher-${clip.index}-$part.f32").readBytes()
                check(bytes.size in 4..(192_000 * 4) && bytes.size % 4 == 0)
                val pcm = FloatArray(bytes.size / 4)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(pcm)
                samples += pcm.size
                val start = SystemClock.elapsedRealtimeNanos()
                val text = model.transcribe(pcm, null)
                times += SystemClock.elapsedRealtimeNanos() - start
                pieces += text
            }
            val hyp = units(pieces.joinToString(" "), clip.lang)
            if (hyp.isNotEmpty()) nonblank++
            edits += distance(clip.ref, hyp)
        }
        check(rows.size == 50 && nonblank > 0)
        times.sort()
        report.appendText("$source spans=${times.size} nonblank=$nonblank ref=${rows.sumOf { it.ref.size }} " +
            "edits=$edits audio_samples=${rows.sumOf { it.samples }} span_samples=$samples " +
            "decode_ms=${times.sum() / 1e6} p50_ms=${times[(times.size - 1) / 2] / 1e6} " +
            "p95_ms=${times[(95 * times.size - 1) / 100] / 1e6} pss_kib=${Debug.getPss()}\n")
    }

    private fun units(text: String, lang: String): List<String> {
        val words = UCharacter.foldCase(Normalizer.normalize(text, Normalizer.Form.NFKC), true)
            .replace(Regex("(?<=\\p{L})['’](?=\\p{L})"), "")
            .split(Regex("[\\p{P}\\p{S}\\s]+"))
            .filter { it.isNotEmpty() }
        if (lang != "zh") return words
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
