package com.kiku.ml.speech

import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.ml.diarize.LiteRtWeSpeaker
import com.kiku.ml.diarize.SherpaOfflineDiarization
import com.kiku.pipeline.asr.VadSegmenter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Real sherpa-onnx inference against externally provisioned files.
 *
 * Nothing here is committed: the fixture is a real 16 kHz mono PCM WAV and the model files are the pinned
 * deliverables placed by the harness. Arguments are passed with
 * `adb shell am instrument -e kiku.fixture.wav ...`; when a required argument is absent the test is skipped,
 * never reported as a pass.
 *
 *   kiku.fixture.wav
 *   kiku.vad.model
 *   kiku.live.encoder / .decoder / .joiner / .tokens
 *   kiku.live.ctc.model / .tokens       (catalogue LIVE_ASR default)
 *   kiku.final.encoder / .decoder / .joiner / .tokens
 *   kiku.diarization.onnx.segmentation / .onnx.embedding   (only for the ONNX pack)
 *   kiku.wespeaker.model
 *   kiku.live.modelType (default nemo_transducer)
 *   kiku.final.modelType (default nemo_transducer)
 */
class SherpaInferenceTest {

    private val args = InstrumentationRegistry.getArguments()

    private fun path(name: String): String? = args.getString(name)?.takeIf { it.isNotBlank() }

    private fun requireFixture(): FloatArray {
        val fixture = path(ARG_FIXTURE)
        assumeTrue("no $ARG_FIXTURE supplied; skipping real inference", fixture != null)
        val file = File(fixture!!)
        assumeTrue("fixture does not exist: $fixture", file.isFile)
        return readWav(file)
    }

    @Test
    fun `silero vad finds speech in a non-silent recording`() = runBlocking {
        val audio = requireFixture()
        val model = path(ARG_VAD)
        assumeTrue("no $ARG_VAD supplied", model != null)
        val vad = SileroVad(File(model!!))
        try {
            vad.prepare({ }, { })
            var speechChunks = 0
            var offset = 0
            while (offset + VadSegmenter.CHUNK_SAMPLES <= audio.size) {
                if (vad.isSpeech(audio.copyOfRange(offset, offset + VadSegmenter.CHUNK_SAMPLES))) {
                    speechChunks++
                }
                offset += VadSegmenter.CHUNK_SAMPLES
            }
            assertTrue("expected at least one speech chunk in a real recording", speechChunks > 0)
        } finally {
            vad.close()
        }
    }

    @Test
    fun `silero vad forks an independent instance`() {
        val model = path(ARG_VAD)
        assumeTrue("no $ARG_VAD supplied", model != null)
        val root = SileroVad(File(model!!))
        val fork = root.fork("them-vad")
        try {
            assertEquals("them-vad", fork.displayName)
            assertTrue("fork must be a distinct native instance", root !== fork)
        } finally {
            root.close()
            fork.close()
        }
    }

    @Test
    fun `streaming CTC produces text for a real recording`() = runBlocking {
        val audio = requireFixture()
        val model = path(ARG_LIVE_CTC_MODEL)
        val tokens = path(ARG_LIVE_CTC_TOKENS)
        assumeTrue("no CTC model arguments supplied", model != null && tokens != null)
        val streaming = SherpaStreamingCtcAsr(
            files = mapOf("model" to File(model!!), "tokens" to File(tokens!!)),
            modelType = path(ARG_LIVE_CTC_MODEL_TYPE) ?: "nemo_ctc"
        )
        val text = try {
            streaming.prepare({ }, { })
            streaming.startStream()
            var offset = 0
            while (offset < audio.size) {
                val end = minOf(audio.size, offset + VadSegmenter.CHUNK_SAMPLES)
                streaming.accept(audio.copyOfRange(offset, end))
                offset = end
            }
            streaming.finishSegment()
        } finally {
            streaming.close()
        }
        assertFalse("streaming CTC transcription must not be empty", text.isBlank())
    }

    @Test
    fun `forked CTC slots decode independent audio on one recognizer`() = runBlocking {
        val audio = requireFixture()
        val model = path(ARG_LIVE_CTC_MODEL)
        val tokens = path(ARG_LIVE_CTC_TOKENS)
        assumeTrue("no CTC model arguments supplied", model != null && tokens != null)
        val root = SherpaStreamingCtcAsr(
            files = mapOf("model" to File(model!!), "tokens" to File(tokens!!)),
            modelType = path(ARG_LIVE_CTC_MODEL_TYPE) ?: "nemo_ctc"
        )
        val first = root.fork("first")
        val second = root.fork("second")
        try {
            root.prepare({ }, { })
            first.startStream()
            second.startStream()
            val boundary = minOf(audio.size, 80_000)
            first.accept(audio.copyOfRange(0, boundary))
            second.accept(audio.copyOfRange(boundary, minOf(audio.size, boundary + 80_000)))
            val firstText = first.finishSegment()
            val secondText = second.finishSegment()
            assertFalse("the first fork must transcribe its own audio", firstText.isBlank())
            assertFalse("the second fork must transcribe its own audio", secondText.isBlank())
        } finally {
            first.close()
            second.close()
            root.close()
        }
    }

    @Test
    fun `streaming and offline transducers produce text for a real recording`() = runBlocking {
        val audio = requireFixture()
        val live = streamingFiles()
        val offline = offlineFiles()
        assumeTrue("streaming model arguments missing", live != null)
        assumeTrue("offline model arguments missing", offline != null)

        val streaming = SherpaStreamingAsr(
            files = live!!,
            modelType = path(ARG_LIVE_MODEL_TYPE) ?: "nemo_transducer"
        )
        val liveText = try {
            streaming.prepare({ }, { })
            streaming.startStream()
            var offset = 0
            while (offset < audio.size) {
                val end = minOf(audio.size, offset + VadSegmenter.CHUNK_SAMPLES)
                streaming.accept(audio.copyOfRange(offset, end))
                offset = end
            }
            streaming.finishSegment()
        } finally {
            streaming.close()
        }
        assertFalse("streaming transcription must not be empty", liveText.isBlank())

        val batch = SherpaOfflineAsr(
            files = offline!!,
            modelType = path(ARG_FINAL_MODEL_TYPE) ?: "nemo_transducer"
        )
        val finalText = try {
            batch.prepare({ }, { })
            batch.transcribe(audio, previousContext = null)
        } finally {
            batch.close()
        }
        assertFalse("final transcription must not be empty", finalText.isBlank())
    }

    @Test
    fun `sherpa ONNX diarization labels real remote audio with structural speakers`() = runBlocking {
        val audio = requireFixture()
        val segmentation = path(ARG_DIARIZATION_SEGMENTATION)
        val embedding = path(ARG_DIARIZATION_EMBEDDING)
        assumeTrue("diarization model arguments missing", segmentation != null && embedding != null)
        val slot = SherpaOfflineDiarization(File(segmentation!!), File(embedding!!))
        val spans = try {
            slot.prepare({ }, { })
            slot.labelSession(audio, listOf(0L until audio.size.toLong()))
        } finally {
            slot.close()
        }
        assertTrue("a real recording must yield at least one diarizer span", spans.isNotEmpty())
        assertTrue("labels must be structural", spans.all { it.speaker.storageKey.isNotBlank() })
    }

    @Test
    fun `litespeaker embedding is finite and unit length`() = runBlocking {
        val audio = requireFixture()
        val model = path(ARG_WESPEAKER)
        assumeTrue("no $ARG_WESPEAKER supplied", model != null)
        val weSpeaker = LiteRtWeSpeaker(File(model!!))
        val embedding = try {
            weSpeaker.prepare({ }, { })
            weSpeaker.embed(audio.copyOfRange(0, minOf(audio.size, 32_000)))
        } finally {
            weSpeaker.close()
        }
        assertTrue("embedding must not be empty", embedding.isNotEmpty())
        assertTrue("embedding must be finite", embedding.all { it.isFinite() })
        val norm = kotlin.math.sqrt(embedding.sumOf { it.toDouble() * it })
        assertEquals("embedding must be unit-normalised", 1.0, norm, 1e-3)
    }

    private fun streamingFiles(): Map<String, File>? {
        val encoder = path(ARG_LIVE_ENCODER) ?: return null
        val decoder = path(ARG_LIVE_DECODER) ?: return null
        val joiner = path(ARG_LIVE_JOINER) ?: return null
        val tokens = path(ARG_LIVE_TOKENS) ?: return null
        return mapOf(
            "encoder" to File(encoder),
            "decoder" to File(decoder),
            "joiner" to File(joiner),
            "tokens" to File(tokens)
        )
    }

    private fun offlineFiles(): Map<String, File>? {
        val encoder = path(ARG_FINAL_ENCODER) ?: return null
        val decoder = path(ARG_FINAL_DECODER) ?: return null
        val joiner = path(ARG_FINAL_JOINER) ?: return null
        val tokens = path(ARG_FINAL_TOKENS) ?: return null
        return mapOf(
            "encoder" to File(encoder),
            "decoder" to File(decoder),
            "joiner" to File(joiner),
            "tokens" to File(tokens)
        )
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 44) { "WAV too short: ${file.absolutePath}" }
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
        const val ARG_VAD = "kiku.vad.model"
        const val ARG_LIVE_ENCODER = "kiku.live.encoder"
        const val ARG_LIVE_DECODER = "kiku.live.decoder"
        const val ARG_LIVE_JOINER = "kiku.live.joiner"
        const val ARG_LIVE_TOKENS = "kiku.live.tokens"
        const val ARG_LIVE_MODEL_TYPE = "kiku.live.modelType"
        const val ARG_LIVE_CTC_MODEL = "kiku.live.ctc.model"
        const val ARG_LIVE_CTC_TOKENS = "kiku.live.ctc.tokens"
        const val ARG_LIVE_CTC_MODEL_TYPE = "kiku.live.ctc.modelType"
        const val ARG_FINAL_ENCODER = "kiku.final.encoder"
        const val ARG_FINAL_DECODER = "kiku.final.decoder"
        const val ARG_FINAL_JOINER = "kiku.final.joiner"
        const val ARG_FINAL_TOKENS = "kiku.final.tokens"
        const val ARG_FINAL_MODEL_TYPE = "kiku.final.modelType"
        const val ARG_DIARIZATION_SEGMENTATION = "kiku.diarization.onnx.segmentation"
        const val ARG_DIARIZATION_EMBEDDING = "kiku.diarization.onnx.embedding"
        const val ARG_WESPEAKER = "kiku.wespeaker.model"
    }
}
