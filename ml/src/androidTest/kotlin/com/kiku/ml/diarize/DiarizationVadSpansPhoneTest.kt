package com.kiku.ml.diarize

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.ml.speech.SileroVad
import com.kiku.pipeline.diarize.DiarizationScore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The production shape: Silero VAD decides speech spans, then the LiteRT diarizer labels exactly those spans.
 * The earlier 18.1 % DER run used whole-file/6 s spans; this checks whether real VAD boundaries change it.
 */
@RunWith(AndroidJUnit4::class)
class DiarizationVadSpansPhoneTest {

    private val root = File("/data/local/tmp")
    private val chunkSamples = 4_096 // 256 ms, the live VAD chunk

    @Test
    fun vadSpansThenDiarization() = runBlocking {
        val pyannote = File(root, "diarization/pyannote-segmentation.tflite")
        val wespeaker = File(root, "diarization/wespeaker-resnet34.tflite")
        val vadModel = File(root, "silero-vad.onnx")
        val audioFile = File(root, "audio/mixture.wav")
        val referenceFile = File(root, "diarization/reference.csv")
        assumeTrue("files not pushed", listOf(pyannote, wespeaker, vadModel, audioFile, referenceFile)
            .all { it.isFile })
        val samples = readWav(audioFile)
        val reference = referenceFile.readLines().filter { it.isNotBlank() }.map { line ->
            val (start, end, speaker) = line.split(",")
            DiarizationScore.Turn(speaker, start.toLong(), end.toLong())
        }

        val vad = SileroVad(vadModel)
        val spans = mutableListOf<LongRange>()
        try {
            vad.prepare({}, {})
            var speechStart = -1
            var offset = 0
            while (offset + chunkSamples <= samples.size) {
                val chunk = samples.copyOfRange(offset, offset + chunkSamples)
                val speech = vad.isSpeech(chunk)
                if (speech && speechStart < 0) speechStart = offset
                if (!speech && speechStart >= 0) {
                    if (offset - speechStart >= 8_000) spans += speechStart.toLong() until offset.toLong()
                    speechStart = -1
                }
                offset += chunkSamples
            }
            if (speechStart >= 0) spans += speechStart.toLong() until offset.toLong()
        } finally {
            vad.close()
        }

        val diarizer = LiteRtDiarization(pyannote, wespeaker, clusterThreshold = 0.5)
        try {
            val loadStart = SystemClock.elapsedRealtime()
            diarizer.prepare({}, {})
            val loadMs = SystemClock.elapsedRealtime() - loadStart
            val inferStart = SystemClock.elapsedRealtime()
            val labeled = diarizer.labelSession(samples, spans)
            val inferMs = SystemClock.elapsedRealtime() - inferStart
            val predicted = labeled.map { DiarizationScore.Turn(it.speaker.storageKey, it.startMs, it.endMs) }
            val report = DiarizationScore.score(reference, predicted)
            Log.i(TAG, "RESULT vadSpans=${spans.size} spansTotalMs=${spans.sumOf { it.last - it.first + 1 } / 16} " +
                "loadMs=$loadMs inferMs=$inferMs rtf=${inferMs / 1000.0 / (samples.size / 16_000.0)} " +
                "der=${report.der} miss=${report.missRate} fa=${report.falseAlarmRate} " +
                "conf=${report.confusionRate} speakers=${report.mapping.size}")
            assertTrue("VAD should find speech spans", spans.isNotEmpty())
            assertTrue("DER sanity bound with VAD spans, got ${report.der}", report.der < 0.35)
        } finally {
            diarizer.close()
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

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
