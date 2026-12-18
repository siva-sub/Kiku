package com.kiku.ml.speech

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.pipeline.asr.AsrOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Compare the saved meeting's remote channel through Parakeet (offline) and the live FastConformer. */
@RunWith(AndroidJUnit4::class)
class ChannelAsrPhoneTest {

    @Test
    fun remoteChannelThroughBothModels() = runBlocking {
        val audioFile = File("/data/local/tmp/session-remote.wav")
        val parakeet = File("/data/local/tmp/asr-parakeet")
        val liveEncoder = File("/data/local/tmp/live-model/encoder.int8.onnx")
        val liveTokens = File("/data/local/tmp/live-model/tokens.txt")
        assumeTrue("fixtures missing", audioFile.isFile && parakeet.isDirectory &&
            liveEncoder.isFile && liveTokens.isFile)
        val samples = readWav(audioFile)
        Log.i(TAG, "AUDIO samples=${samples.size} seconds=${samples.size / 16_000}")

        val offline = SherpaOfflineAsr(
            mapOf(
                "encoder" to File(parakeet, "encoder.int8.onnx"),
                "decoder" to File(parakeet, "decoder.int8.onnx"),
                "joiner" to File(parakeet, "joiner.int8.onnx"),
                "tokens" to File(parakeet, "tokens.txt")
            ),
            displayName = "Parakeet TDT v3 int8"
        )
        try {
            offline.prepare({}, {})
            val text = offline.transcribe(samples, null, AsrOptions.FOR_MEETING)
            Log.i(TAG, "PARAKEET ${text.replace('\n', ' ').take(900)}")
        } finally {
            offline.close()
        }

        val live = SherpaStreamingCtcAsr(
            mapOf("model" to liveEncoder, "tokens" to liveTokens),
            name = "live-fastconformer-ctc-en-80ms-int8"
        )
        try {
            live.prepare({}, {})
            live.startStream()
            var offset = 0
            while (offset < samples.size) {
                val until = minOf(samples.size, offset + 4_096)
                live.accept(samples.copyOfRange(offset, until))
                offset = until
            }
            val text = live.finishSegment()
            Log.i(TAG, "LIVE ${text.replace('\n', ' ').take(900)}")
        } finally {
            live.close()
        }
        Unit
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
