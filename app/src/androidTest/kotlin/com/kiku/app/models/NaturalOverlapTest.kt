package com.kiku.app.models

import android.icu.lang.UCharacter
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.KikuControllerHost
import com.kiku.app.controller.ModelUiState
import com.kiku.core.SlotName
import com.kiku.ml.speech.SpecialistModels
import com.kiku.pipeline.asr.SpecialistAsr
import com.kiku.pipeline.asr.SpeechRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.Normalizer

/**
 * Local paired AMI measurement. Eight windows selected solely by human word timings. No microphone,
 * persisted transcript, LID decisions, VAD, third-party services, or speaker profiles. Compare mono
 * plus an empty lane with each pair under the same minimum-permutation word error metric.
 */
class NaturalOverlapTest {
    @Test fun pairedEnglishCollisions() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kiku.overlap") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(BuildConfig.DEBUG && BuildConfig.OFFLINE_EDITION == "speech")
        check(context.packageName == "com.kiku.app.offline.speech")
        val bytes = File(context.filesDir, "overlap.bin").readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(digest == "d3195cb28eab31897dafcd9cc5d81bf5d0530f429339e55de5c61b5edad69b87")
        val controller = checkNotNull(KikuControllerHost.controllerOrNull())
        withTimeout(240_000L) {
            controller.state.first { state ->
                check(state.models.none { it.state is ModelUiState.Failed })
                state.models.isNotEmpty() && state.models.all { it.installed }
            }
        }
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val report = JSONObject().put("eligible", input.readInt()).put("model", Build.MODEL)
        val cases = List(8) { readCase(input) }
        check(input.read() == -1 && cases.sumOf { it.words } == 121)
        AndroidModelRepository(context).use { repo ->
            checkNotNull(repo.leaseForSlot(SlotName.LIVE_ASR)).use { lease ->
                val fast = lease.files.getValue("compact.onnx")
                check(fast.length() == 5_722_909L)
                val started = now()
                val asr = SpecialistModels.recognizer(lease.files)
                try {
                    asr.prepare({}, {})
                    asr.useImportLanguage(SpeechRoute.ENGLISH)
                    asr.preload(setOf(SpeechRoute.ENGLISH)) { error("English model unavailable") }
                    report.put("asrOpenMs", now() - started)
                    Splitter("FastSeparator", fast).use { compact ->
                        Splitter("SepFormer", lease.files.getValue("sepformer_int8.onnx")).use { sep ->
                            measure(cases, asr, compact, sep, report)
                        }
                    }
                } finally { asr.close() }
            }
        }
        File(context.filesDir, "overlap.json").writeText(report.toString())
    }

    private data class Case(val start: Int, val dual: Int, val refs: List<List<String>>, val pcm: FloatArray) {
        val words = refs.sumOf { it.size }
    }

    private fun readCase(input: DataInputStream): Case {
        val start = input.readInt()
        val dual = input.readInt()
        check(start % 4000 == 0 && dual in 240..4000)
        val refs = List(2) {
            ByteArray(input.readUnsignedShort()).also { input.readFully(it) }.decodeToString().split(" ")
        }
        val raw = ByteArray(128_000).also { input.readFully(it) }
        val pcm = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return Case(start, dual, refs, FloatArray(64_000) { pcm.get() / 32768f })
    }

    private suspend fun measure(
        cases: List<Case>, asr: SpecialistAsr, compact: Splitter, sep: Splitter, report: JSONObject
    ) {
        val rows = JSONArray()
        for ((index, case) in cases.withIndex()) {
            val start = now()
            val mono = decode(asr, case.pcm)
            val monoMs = now() - start
            val baseline = score(case.refs, mono, emptyList())
            val row = JSONObject().put("startMs", case.start).put("maxDualMs", case.dual)
                .put("words", case.words).put("monoEdits", baseline).put("monoMs", monoMs)
                .put("monoBlank", mono.isEmpty())
            val arms = listOf("compact" to compact, "sepformer" to sep)
            for ((label, model) in if (index % 2 == 0) arms else arms.reversed()) {
                val begin = now()
                val tracks = model.separate(case.pcm)
                val split = now()
                check(tracks.size in listOf(0, 2))
                val texts = tracks.map { track ->
                    check(track.size == case.pcm.size && track.all { it.isFinite() })
                    decode(asr, track)
                }
                val done = now()
                val usable = texts.size == 2 && texts.all { it.isNotEmpty() } && texts[0] != texts[1]
                val errors = if (texts.isEmpty()) case.words else score(case.refs, texts[0], texts[1])
                row.put(label, JSONObject().put("splitMs", split - begin).put("totalMs", done - begin)
                    .put("lanes", tracks.size).put("nonblank", texts.count { it.isNotEmpty() })
                    .put("edits", errors).put("fallback", !usable).put("guardedEdits", if (usable) errors else baseline))
            }
            rows.put(row)
        }
        report.put("cases", rows)
    }

    /** Invoke the actual debug-edition implementations. FastSeparator is internal to the ML module.
     * Both are absent in alternative builds. First split includes construction and graph opening. */
    private class Splitter(name: String, file: File) : AutoCloseable {
        private val type = Class.forName("com.kiku.ml.speech.$name")
        private val run = type.getMethod("separate", FloatArray::class.java)
        private val model = lazy { type.getConstructor(File::class.java).newInstance(file) as AutoCloseable }

        fun separate(pcm: FloatArray): List<FloatArray> {
            val result = run.invoke(model.value, pcm) as List<*>
            return result.map { it as FloatArray }
        }

        override fun close() { if (model.isInitialized()) model.value.close() }
    }

    private suspend fun decode(asr: SpecialistAsr, audio: FloatArray): List<String> {
        val text = Normalizer.normalize(asr.transcribe(audio, null), Normalizer.Form.NFKC)
        return UCharacter.foldCase(text, true).replace(Regex("\\p{P}"), "")
            .split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

    private fun score(ref: List<List<String>>, a: List<String>, b: List<String>) = minOf(
        edits(ref[0], a) + edits(ref[1], b), edits(ref[0], b) + edits(ref[1], a)
    )

    private fun edits(ref: List<String>, words: List<String>): Int {
        var last = IntArray(words.size + 1) { it }
        ref.forEachIndexed { i, token ->
            val row = IntArray(last.size)
            row[0] = i + 1
            words.forEachIndexed { j, word ->
                row[j + 1] = minOf(row[j] + 1, last[j + 1] + 1, last[j] + if (token == word) 0 else 1)
            }
            last = row
        }
        return last.last()
    }

    private fun now() = SystemClock.elapsedRealtime()
}
