package com.kiku.ml.diarize

import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.diarize.LocalSpeakerTurn
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Real LiteRT inference against the pinned catalogue `.tflite` files, provisioned by the harness.
 *
 *   kiku.fixture.wav
 *   kiku.wespeaker.model
 *   kiku.diarization.segmentation
 *   kiku.diarization.embedding
 *
 * The contract asserted here is the model card's: WeSpeaker `[1,298,80]` fbank → `[1,256]` unit embedding;
 * pyannote 1 s chunks with LSTM state → 56×7 powerset frames. A mismatch fails rather than silently producing
 * a fabricated speaker.
 */
class LiteRtInferenceTest {

    private val args = InstrumentationRegistry.getArguments()

    private fun path(name: String): String? = args.getString(name)?.takeIf { it.isNotBlank() }

    private fun fixture(): FloatArray {
        val fixturePath = path(ARG_FIXTURE)
        assumeTrue("no $ARG_FIXTURE supplied", fixturePath != null)
        val file = File(fixturePath!!)
        assumeTrue("fixture does not exist: $fixturePath", file.isFile)
        return readWav(file)
    }

    @Test
    fun `wespeaker returns a finite unit embedding for a real recording`() = runBlocking {
        val model = path(ARG_WESPEAKER)
        assumeTrue("no $ARG_WESPEAKER supplied", model != null)
        val audio = fixture()
        val weSpeaker = LiteRtWeSpeaker(File(model!!))
        val embedding = try {
            weSpeaker.prepare({ }, { })
            weSpeaker.embed(audio.copyOfRange(0, minOf(audio.size, 48_000)))
        } finally {
            weSpeaker.close()
        }
        assertTrue("embedding must not be empty", embedding.isNotEmpty())
        assertTrue("embedding must be finite", embedding.all { it.isFinite() })
        val norm = kotlin.math.sqrt(embedding.sumOf { it.toDouble() * it })
        assertEquals("embedding must be unit-normalised", 1.0, norm, 1e-3)
    }

    @Test
    fun `pyannote streaming chunks produce local speaker turns`() {
        val model = path(ARG_SEGMENTATION)
        assumeTrue("no $ARG_SEGMENTATION supplied", model != null)
        val audio = fixture()
        val segmentation = LiteRtPyannoteSegmentation(File(model!!))
        val turns = try {
            segmentation.prepare({ }, { })
            segmentation.turns(audio.copyOfRange(0, minOf(audio.size, 160_000)))
        } finally {
            segmentation.close()
        }
        assertTrue("a real recording must produce at least one turn", turns.isNotEmpty())
        assertTrue("turn times must be ordered", turns.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
    }

    @Test
    fun `pyannote source streaming matches in-memory turns`() = runBlocking {
        val model = path(ARG_SEGMENTATION)
        assumeTrue("no $ARG_SEGMENTATION supplied", model != null)
        val audio = fixture()
        val segmentation = LiteRtPyannoteSegmentation(File(model!!))
        val inMemory: List<LocalSpeakerTurn>
        val streamed: List<LocalSpeakerTurn>
        try {
            segmentation.prepare({ }, { })
            inMemory = segmentation.turns(audio)
            streamed = segmentation.turns(FloatArrayAudioSource(audio))
        } finally {
            segmentation.close()
        }
        assertEquals("the LSTM state must span the source chunks exactly as the array path does", inMemory, streamed)
    }

    @Test
    fun `litert labelSource separates speakers through bounded reads`() = runBlocking {
        val segmentation = path(ARG_SEGMENTATION)
        val embedding = path(ARG_EMBEDDING)
        assumeTrue("diarization model arguments missing", segmentation != null && embedding != null)
        val audio = fixture()
        val slot = LiteRtDiarization(File(segmentation!!), File(embedding!!))
        val inMemory = FloatArrayAudioSource(audio)
        // The bounded path is the production contract: no single read may materialise the whole recording.
        val boundedSentinel = object : AudioSource {
            override val sampleCount: Long get() = inMemory.sampleCount
            override fun read(startSample: Long, count: Int): FloatArray {
                require(count <= 48_000) { "read $count samples; the diarizer must stay bounded" }
                return inMemory.read(startSample, count)
            }
        }
        val spans = try {
            slot.prepare({ }, { })
            slot.labelSource(boundedSentinel, listOf(0L until audio.size.toLong()))
        } finally {
            slot.close()
        }
        assertTrue("a real recording must yield diarizer spans", spans.isNotEmpty())
        val labels = spans.map { it.speaker }.distinct()
        assertTrue("a multi-speaker fixture must yield more than one structural label, got $labels", labels.size >= 2)
        assertTrue("labels must be structural", labels.all { it is SpeakerLabel.Them || it is SpeakerLabel.Remote })
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 44) { "WAV too short" }
        require(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "not a RIFF file" }
        require(String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "not a WAVE file" }
        var offset = 12
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var dataStart = -1
        var dataBytes = 0
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = buffer.getInt(offset + 4)
            val body = offset + 8
            if (id == "fmt " && size >= 16) {
                channels = buffer.getShort(body + 2).toInt()
                sampleRate = buffer.getInt(body + 4)
                bits = buffer.getShort(body + 14).toInt()
            } else if (id == "data") {
                dataStart = body
                dataBytes = minOf(size, bytes.size - body)
            }
            offset = body + size + (size and 1)
        }
        require(dataStart >= 0) { "WAV has no data chunk" }
        require(channels == 1) { "expected mono WAV, got $channels channels" }
        require(sampleRate == 16_000) { "expected 16 kHz WAV, got $sampleRate" }
        require(bits == 16) { "expected 16-bit PCM WAV, got $bits-bit" }
        val samples = ShortArray(dataBytes / 2)
        for (i in samples.indices) samples[i] = buffer.getShort(dataStart + i * 2)
        return FloatArray(samples.size) { samples[it] / 32768.0f }
    }

    private companion object {
        const val ARG_FIXTURE = "kiku.fixture.wav"
        const val ARG_WESPEAKER = "kiku.wespeaker.model"
        const val ARG_SEGMENTATION = "kiku.diarization.segmentation"
        const val ARG_EMBEDDING = "kiku.diarization.embedding"
    }
}
