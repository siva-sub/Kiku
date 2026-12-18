package com.kiku.ml.diarize

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.pipeline.diarize.DiarizationScore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** On-phone diarization: the catalogue LiteRT pyannote+WeSpeaker pack on the controlled two-speaker mixture. */
@RunWith(AndroidJUnit4::class)
class DiarizationPhoneTest {

    private val root = File("/data/local/tmp")

    @Test
    fun diarizationOnThePhone() = runBlocking {
        val pyannote = File(root, "diarization/pyannote-segmentation.tflite")
        val wespeaker = File(root, "diarization/wespeaker-resnet34.tflite")
        val audioFile = File(root, "audio/mixture.wav")
        val referenceFile = File(root, "diarization/reference.csv")
        assumeTrue("diarization files not pushed", pyannote.isFile && wespeaker.isFile &&
            audioFile.isFile && referenceFile.isFile)
        val samples = readWav(audioFile)
        val reference = referenceFile.readLines().filter { it.isNotBlank() }.map { line ->
            val (start, end, speaker) = line.split(",")
            DiarizationScore.Turn(speaker, start.toLong(), end.toLong())
        }
        val slot = LiteRtDiarization(pyannote, wespeaker, clusterThreshold = 0.4)
        try {
            val loadStart = SystemClock.elapsedRealtime()
            slot.prepare({}, {})
            val loadMs = SystemClock.elapsedRealtime() - loadStart
            val segments = listOf(0L until samples.size.toLong())
            val inferStart = SystemClock.elapsedRealtime()
            val spans = slot.labelSession(samples, segments)
            val inferMs = SystemClock.elapsedRealtime() - inferStart
            val predicted = spans.map {
                DiarizationScore.Turn(it.speaker.storageKey, it.startMs, it.endMs)
            }
            val report = DiarizationScore.score(reference, predicted)
            val rtf = (inferMs / 1000.0) / (samples.size / 16_000.0)
            Log.i(TAG, "SPANS " + spans.take(24).joinToString { "${it.speaker.storageKey}:${it.startMs}-${it.endMs}" })
            Log.i(TAG, "RESULT model=LiteRT pyannote3+WeSpeaker condition=mixture loadMs=$loadMs " +
                "inferMs=$inferMs rtf=$rtf der=${report.der} miss=${report.missRate} " +
                "fa=${report.falseAlarmRate} conf=${report.confusionRate} speakers=${report.mapping.size} " +
                "segments=${spans.size}")
            assertTrue("DER sanity bound on phone, got ${report.der}", report.der < 0.6)
        } finally {
            slot.close()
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
        error("no data chunk in ${file.name}")
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"

        /** Six seconds approximates a VAD speech span better than one-second chunks. */
        const val CHUNK = 96_000
    }
}
