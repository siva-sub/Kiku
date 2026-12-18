package com.kiku.ml.speech

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.transcript.WerScore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.sqrt

/**
 * On-phone ASR smoke row: the pinned sherpa int8 exports Kiku ships, on a known public sample, clean and at
 * 5 dB SNR white noise. Files are pushed to /data/local/tmp; nothing is downloaded by the test.
 */
@RunWith(AndroidJUnit4::class)
class AsrPhoneBakeoffTest {

    private val root = File("/data/local/tmp")
    private val reference =
        "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    @Test
    fun parakeetAndBarkOnThePhone() = runBlocking {
        val jfk = File(File(root, "futo-stream"), "jfk.wav")
        val models = mapOf(
            "Parakeet TDT v3 int8" to File(root, "asr-parakeet"),
            "Underdog-Bark 3.0 int8" to File(root, "asr-bark")
        )
        assumeTrue("models/audio not on the device", jfk.isFile && models.values.all { dir ->
            File(dir, "encoder.int8.onnx").isFile && File(dir, "tokens.txt").isFile
        })
        val clean = readWav(jfk)
        val noisy = addNoise(clean, 5.0, seed = 7)
        val rows = mutableListOf<Map<String, Any>>()
        for ((name, dir) in models) {
            val files = mapOf(
                "encoder" to File(dir, "encoder.int8.onnx"),
                "decoder" to File(dir, "decoder.int8.onnx"),
                "joiner" to File(dir, "joiner.int8.onnx"),
                "tokens" to File(dir, "tokens.txt")
            )
            val slot = SherpaOfflineAsr(files, displayName = name)
            try {
                val loadStart = SystemClock.elapsedRealtime()
                slot.prepare({}, {})
                val loadMs = SystemClock.elapsedRealtime() - loadStart
                for ((condition, samples) in listOf("clean" to clean, "white noise 5 dB" to noisy)) {
                    val started = SystemClock.elapsedRealtime()
                    val text = slot.transcribe(samples, null, AsrOptions.FOR_MEETING)
                    val elapsedMs = SystemClock.elapsedRealtime() - started
                    val wer = WerScore.score(reference, text).wer
                    val rtf = (elapsedMs / 1000.0) / (samples.size / 16_000.0)
                    Log.i(TAG, "RESULT model=$name condition=$condition loadMs=$loadMs inferMs=$elapsedMs " +
                        "rtf=$rtf wer=$wer text=$text")
                    rows += mapOf(
                        "model" to name, "condition" to condition, "loadMs" to loadMs,
                        "inferMs" to elapsedMs, "rtf" to rtf, "wer" to wer, "hypothesis" to text
                    )
                }
            } finally {
                slot.close()
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val out = File(context.getExternalFilesDir(null), "asr-phone-bakeoff.json")
        out.writeText(rows.joinToString(",\n", prefix = "[\n", postfix = "\n]") { row ->
            row.entries.joinToString(",", "{", "}") { (key, value) ->
                "\"$key\":" + if (value is String) "\"${value.replace("\"", "\\\"")}\"" else "$value"
            }
        })
        Log.i(TAG, "RESULT file=${out.absolutePath}")
        assertTrue("every row should be a usable transcript", rows.all { (it["wer"] as Double) < 0.3 })
    }

    private fun addNoise(samples: FloatArray, snrDb: Double, seed: Int): FloatArray {
        var power = 0.0
        for (value in samples) power += value.toDouble() * value
        power /= samples.size
        val amplitude = sqrt(power / Math.pow(10.0, snrDb / 10.0))
        val random = Random(seed.toLong())
        return FloatArray(samples.size) { (samples[it] + random.nextGaussian() * amplitude).toFloat() }
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 12
        while (cursor + 8 <= bytes.size) {
            val id = String(bytes, cursor, 4, Charsets.US_ASCII)
            val size = buffer.getInt(cursor + 4)
            if (id == "data") {
                val offset = cursor + 8
                return FloatArray(size / 2) { index -> buffer.getShort(offset + index * 2) / 32_768f }
            }
            cursor += 8 + size + (size and 1)
        }
        error("no data chunk in ${file.name}")
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
