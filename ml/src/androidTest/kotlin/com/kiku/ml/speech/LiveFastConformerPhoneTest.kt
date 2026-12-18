package com.kiku.ml.speech

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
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

/** The live meeting model on a known-clean public sample, so its WER is not confused with the capture path. */
@RunWith(AndroidJUnit4::class)
class LiveFastConformerPhoneTest {

    private val reference =
        "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    @Test
    fun liveModelWerOnKnownAudio() = runBlocking {
        val encoder = File("/data/local/tmp/live-model/encoder.int8.onnx")
        val tokens = File("/data/local/tmp/live-model/tokens.txt")
        val audioFile = File("/data/local/tmp/futo-stream/jfk.wav")
        assumeTrue("live model files missing", encoder.isFile && tokens.isFile && audioFile.isFile)
        val asr = SherpaStreamingCtcAsr(
            mapOf("model" to encoder, "tokens" to tokens),
            name = "live-fastconformer-ctc-en-80ms-int8"
        )
        try {
            asr.prepare({}, {})
            asr.startStream()
            val samples = readWav(audioFile)
            var offset = 0
            while (offset < samples.size) {
                val until = minOf(samples.size, offset + 4_096)
                asr.accept(samples.copyOfRange(offset, until))
                offset = until
            }
            val started = SystemClock.elapsedRealtime()
            val text = asr.finishSegment()
            val elapsed = SystemClock.elapsedRealtime() - started
            val wer = WerScore.score(reference, text).wer
            Log.i(TAG, "RESULT model=live-fastconformer fastConformer=true audio=11s wer=$wer " +
                "finishMs=$elapsed text=${text.replace('\n',' ')}")
            assertTrue("live model should produce text", text.isNotBlank())
        } finally {
            asr.close()
        }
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
        error("no data chunk")
    }

    private companion object { const val TAG = "KIKU_BAKEOFF" }
}
