package com.kiku.ml.futo

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.ml.diarize.LiteRtWeSpeaker
import com.kiku.ml.speech.SherpaStreamingCtcAsr
import com.kiku.pipeline.speaker.SpeakerMatching
import com.kiku.pipeline.transcript.WerScore
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Live-stack bake-off on the phone: current FastConformer vs FUTO streaming CTC on known JFK audio, and
 * WeSpeaker vs FUTO sv speaker embeddings on known turns of the two-speaker mixture.
 */
@RunWith(AndroidJUnit4::class)
class LiveStackBakeoffPhoneTest {

    private val reference =
        "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    @Test
    fun liveAsrAndSpeakerId() = runBlocking {
        val jfk = File("/data/local/tmp/futo-stream/jfk.wav")
        val liveEncoder = File("/data/local/tmp/live-model/encoder.int8.onnx")
        val liveTokens = File("/data/local/tmp/live-model/tokens.txt")
        val futoDir = File("/data/local/tmp/futo-stream")
        val mixture = File("/data/local/tmp/audio/mixture.wav")
        val referenceCsv = File("/data/local/tmp/diarization/reference.csv")
        assumeTrue("fixtures missing", jfk.isFile && liveEncoder.isFile && liveTokens.isFile &&
            File(futoDir, "stream_c16r4.onnx").isFile && mixture.isFile && referenceCsv.isFile)

        val audio = readWav(jfk)
        val live = SherpaStreamingCtcAsr(mapOf("model" to liveEncoder, "tokens" to liveTokens),
            name = "live-fastconformer-ctc-en-80ms-int8")
        try {
            live.prepare({}, {})
            live.startStream()
            val started = SystemClock.elapsedRealtime()
            feed(audio) { live.accept(it) }
            val text = live.finishSegment()
            val ms = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "RESULT asr=live-fastconformer wer=${WerScore.score(reference, text).wer} " +
                "inferMs=$ms rtf=${ms / 1000.0 / (audio.size / 16_000.0)} text=${text.take(180)}")
        } finally {
            live.close()
        }

        val futo = FutoStreamingAsr(futoDir)
        try {
            futo.prepare({}, {})
            futo.startStream()
            val started = SystemClock.elapsedRealtime()
            feed(audio) { futo.accept(it) }
            val text = futo.finishSegment()
            val ms = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "RESULT asr=futo-streaming wer=${WerScore.score(reference, text).wer} " +
                "inferMs=$ms rtf=${ms / 1000.0 / (audio.size / 16_000.0)} text=${text.take(180)}")
        } finally {
            futo.close()
        }

        val samples = readWav(mixture)
        val turns = referenceCsv.readLines().filter { it.isNotBlank() }.map { line ->
            val (start, end, speaker) = line.split(",")
            Triple(speaker, start.toLong() * 16, end.toLong() * 16)
        }
        val wespeaker = LiteRtWeSpeaker(File("/data/local/tmp/diarization/wespeaker-resnet34.tflite"))
        val futoSv = FutoSpeakerEmbedder(futoDir)
        try {
            wespeaker.prepare({}, {})
            futoSv.prepare({}, {})
            for ((name, embed) in listOf<Pair<String, suspend (FloatArray) -> FloatArray>>(
                "wespeaker" to { wespeaker.embed(it) },
                "futo-sv" to { futoSv.embed(it) }
            )) {
                val started = SystemClock.elapsedRealtime()
                val a = turns.filter { it.first == "A" }.take(3).map { embed(slice(samples, it)) }
                val b = turns.filter { it.first == "B" }.take(3).map { embed(slice(samples, it)) }
                val sameA = SpeakerMatching.cosine(a[0], a[1])
                val sameB = SpeakerMatching.cosine(b[0], b[1])
                val cross = SpeakerMatching.cosine(a[0], b[0])
                val ms = SystemClock.elapsedRealtime() - started
                Log.i(TAG, "RESULT speaker=$name sameA=$sameA sameB=$sameB cross=$cross embedMs=$ms dims=${a[0].size}")
            }
        } finally {
            wespeaker.close()
            futoSv.close()
        }
    }

    private suspend fun feed(audio: FloatArray, accept: suspend (FloatArray) -> String) {
        var offset = 0
        while (offset < audio.size) {
            val until = minOf(audio.size, offset + 4_096)
            accept(audio.copyOfRange(offset, until))
            offset = until
        }
    }

    private fun slice(samples: FloatArray, turn: Triple<String, Long, Long>): FloatArray =
        samples.copyOfRange(turn.second.toInt(), minOf(samples.size, turn.third.toInt()))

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
