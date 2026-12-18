package com.kiku.ml.desertant

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.diarize.DiarizationScore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Who (Desert Ant) on the phone: provision, diarize the controlled mixture, score it. */
@RunWith(AndroidJUnit4::class)
class WhoPhoneTest {

    private val audioFile = File("/data/local/tmp/audio/mixture.wav")
    private val referenceFile = File("/data/local/tmp/diarization/reference.csv")

    @Test
    fun whoDiarizesTheMixture() = runBlocking {
        assumeTrue("mixture files not pushed", audioFile.isFile && referenceFile.isFile)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val slot = WhoDiarizationSlot(context)
        try {
            if (!slot.isDownloaded()) {
                val latch = CountDownLatch(1)
                var failure: Throwable? = null
                val started = SystemClock.elapsedRealtime()
                slot.download({ progress -> Log.i(TAG, "DOWNLOAD $progress") }, { error ->
                    failure = error
                    latch.countDown()
                })
                latch.await(10, TimeUnit.MINUTES)
                Log.i(TAG, "DOWNLOAD_DONE ms=${SystemClock.elapsedRealtime() - started} " +
                    "downloaded=${slot.isDownloaded()} error=${failure?.let { it::class.simpleName }}")
            }
            assumeTrue("Who model could not be provisioned: ${slot.status()}", slot.isDownloaded())
            slot.prepare({}, {})
            val samples = readWav(audioFile)
            val started = SystemClock.elapsedRealtime()
            val turns = slot.turns(samples)
            val elapsed = SystemClock.elapsedRealtime() - started
            val reference = referenceFile.readLines().filter { it.isNotBlank() }.map { line ->
                val (start, end, speaker) = line.split(",")
                DiarizationScore.Turn(speaker, start.toLong(), end.toLong())
            }
            val predicted = turns.map { DiarizationScore.Turn("speaker-${it.speaker}", it.startMs, it.endMs) }
            val report = DiarizationScore.score(reference, predicted)
            Log.i(TAG, "RESULT who turns=${turns.size} ms=$elapsed der=${report.der} " +
                "miss=${report.missRate} fa=${report.falseAlarmRate} conf=${report.confusionRate} " +
                "rtf=${elapsed / 1000.0 / (samples.size / 16_000.0)}")
            assertTrue("Who should produce turns", turns.isNotEmpty())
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
        error("no data chunk")
    }

    private companion object {
        const val TAG = "KIKU_BAKEOFF"
    }
}
