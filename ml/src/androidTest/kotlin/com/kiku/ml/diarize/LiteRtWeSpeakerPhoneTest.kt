package com.kiku.ml.diarize

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.pipeline.speaker.SpeakerMatching
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Is the LiteRT WeSpeaker half usable on its own? Same-speaker turns must beat different-speaker turns. */
@RunWith(AndroidJUnit4::class)
class LiteRtWeSpeakerPhoneTest {

    private val root = File("/data/local/tmp")

    @Test
    fun weSpeakerSeparatesTheTwoSpeakers() = runBlocking {
        val model = File(root, "diarization/wespeaker-resnet34.tflite")
        val audioFile = File(root, "audio/mixture.wav")
        val referenceFile = File(root, "diarization/reference.csv")
        assumeTrue("files not pushed", model.isFile && audioFile.isFile && referenceFile.isFile)
        val samples = readWav(audioFile)
        val turns = referenceFile.readLines().filter { it.isNotBlank() }.map { line ->
            val (start, end, speaker) = line.split(",")
            Triple(speaker, start.toLong(), end.toLong())
        }
        val identifier = LiteRtWeSpeaker(model)
        try {
            identifier.prepare({}, {})
            suspend fun embed(turn: Triple<String, Long, Long>): FloatArray {
                val start = (turn.second * 16).toInt()
                val end = (turn.third * 16).toInt()
                val segment = samples.copyOfRange(start, minOf(end, start + 3 * 16_000))
                return identifier.embed(segment)
            }
            val a = turns.filter { it.first == "A" }.take(3).map { embed(it) }
            val b = turns.filter { it.first == "B" }.take(3).map { embed(it) }
            fun cosine(x: FloatArray, y: FloatArray) = SpeakerMatching.cosine(x, y).toFloat()
            val sameA = cosine(a[0], a[1]); val sameB = cosine(b[0], b[1])
            val cross = cosine(a[0], b[0])
            val norms = (a + b).map { vector -> kotlin.math.sqrt(vector.sumOf { (it * it).toDouble() }).toFloat() }
            Log.i(TAG, "RESULT weSpeaker sameA=$sameA sameB=$sameB cross=$cross norms=$norms")
            assertTrue("same-speaker similarity should beat cross-speaker", minOf(sameA, sameB) > cross + 0.05)
        } finally {
            identifier.close()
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
    }
}
