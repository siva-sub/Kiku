package com.kiku.ml.futo

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.pipeline.transcript.WerScore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Proves the Android ONNX Runtime path, not just the desktop one: the real `stream_c16r4` graph + 400 MB
 * external weights pushed to `/data/local/tmp/futo-stream`, driven through the adapter's window/cache/flush
 * logic, must recover the JFK sentence. Skipped when the files are not on the device.
 */
@RunWith(AndroidJUnit4::class)
class FutoStreamingAndroidTest {

    private val directory = File("/data/local/tmp/futo-stream")
    private val reference =
        "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    @Test
    fun `the streaming graph runs on Android and recovers the sentence`() = runTest {
        assumeTrue(
            "model files are not on the device",
            File(directory, "stream_c16r4.onnx").canRead() &&
                File(directory, "asr4all.onnx.data").canRead() &&
                File(directory, "metadata.json").canRead() &&
                File(directory, "jfk.wav").canRead()
        )
        val audio = readWav(File(directory, "jfk.wav"))
        val loadStart = SystemClock.elapsedRealtime()
        val asr = FutoStreamingAsr(directory)
        try {
            asr.prepare({}, {})
            val loadMs = SystemClock.elapsedRealtime() - loadStart
            val inferStart = SystemClock.elapsedRealtime()
            asr.startStream()
            var offset = 0
            while (offset < audio.size) {
                val until = minOf(audio.size, offset + 4_096)
                asr.accept(audio.copyOfRange(offset, until))
                offset = until
            }
            val text = asr.finishSegment()
            val inferMs = SystemClock.elapsedRealtime() - inferStart
            val rtf = (inferMs / 1000.0) / (audio.size / 16_000.0)
            val wer = WerScore.score(reference, text).wer
            Log.i("KIKU_BAKEOFF", "RESULT model=FUTO streaming c16r4 condition=clean loadMs=$loadMs " +
                "inferMs=$inferMs rtf=$rtf wer=$wer text=$text")
            assertTrue("expected WER < 0.15 on Android, got $wer for '$text'", wer < 0.15)
        } finally {
            asr.close()
        }
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 12
        var dataOffset = -1
        var dataSize = 0
        while (cursor + 8 <= bytes.size) {
            val id = String(bytes, cursor, 4, Charsets.US_ASCII)
            val size = buffer.getInt(cursor + 4)
            if (id == "data") {
                dataOffset = cursor + 8
                dataSize = size
                break
            }
            cursor += 8 + size + (size and 1)
        }
        require(dataOffset >= 0) { "no data chunk" }
        return FloatArray(dataSize / 2) { index ->
            buffer.getShort(dataOffset + index * 2) / 32_768f
        }
    }
}
