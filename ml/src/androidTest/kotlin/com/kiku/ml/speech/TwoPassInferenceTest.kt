package com.kiku.ml.speech

import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.ml.diarize.LiteRtDiarization
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.asr.StreamAudio
import com.kiku.pipeline.asr.TwoPassTranscription
import com.kiku.pipeline.diarize.SpeakerSpan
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
 * End-to-end two-pass run with the real catalogue files: Silero VAD, streaming FastConformer CTC as the
 * live model, LiteRT pyannote + WeSpeaker diarization, then a second CTC recogniser as the final model.
 *
 * This proves the lifetime order (live and diarizer closed before the final prepare) and that both passes
 * report the same stable span ids on real audio. The final model here is the streaming export used in batch
 * mode because the harness provisions no 650 MB offline pack; it still exercises the real final prepare,
 * transcribe and span alignment path.
 */
class TwoPassInferenceTest {

    private val args = InstrumentationRegistry.getArguments()

    private fun path(name: String): String? = args.getString(name)?.takeIf { it.isNotBlank() }

    @Test
    fun `two passes over real audio share spans and close the live model first`() = runBlocking {
        val fixture = path(ARG_FIXTURE)
        val vadModel = path(ARG_VAD)
        val ctcModel = path(ARG_CTC_MODEL)
        val ctcTokens = path(ARG_CTC_TOKENS)
        val segmentation = path(ARG_SEGMENTATION)
        val embedding = path(ARG_EMBEDDING)
        assumeTrue(
            "fixture/VAD/CTC/diarization arguments missing",
            fixture != null && vadModel != null && ctcModel != null && ctcTokens != null &&
                segmentation != null && embedding != null
        )
        val audio = readWav(File(fixture!!))
        val files = mapOf("model" to File(ctcModel!!), "tokens" to File(ctcTokens!!))
        val live = SherpaStreamingCtcAsr(files, modelType = "nemo_ctc")
        val final = SherpaStreamingCtcAsr(files, name = "batch CTC", modelType = "nemo_ctc")
        val vad = SileroVad(File(vadModel!!))
        val diarizer = LiteRtDiarization(File(segmentation!!), File(embedding!!))
        val phases = mutableListOf<String>()
        val coordinator = TwoPassTranscription(
            sessionId = "inference-session",
            live = live,
            final = final,
            vad = vad,
            diarizer = diarizer,
            silenceTimeoutMs = 1_000,
            onPhase = { phases += it }
        )
        val result = try {
            coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio))))
        } finally {
            // TwoPass closes every slot it prepares; this only guards the assertion path if prepare failed.
            runCatching { live.close() }
            runCatching { final.close() }
            runCatching { vad.close() }
            runCatching { diarizer.close() }
        }

        assertTrue("real audio must produce VAD spans", result.spans.isNotEmpty())
        assertEquals("both passes must report the same spans", result.spans, result.live.map { it.span })
        assertEquals("both passes must report the same spans", result.spans, result.final.map { it.span })
        assertTrue("live pass must produce some text", result.live.any { it.text.isNotBlank() })
        assertTrue("final pass must produce some text", result.final.any { it.text.isNotBlank() })
        assertTrue("diarization must produce spans on a multi-speaker fixture", result.diarization.isNotEmpty())
        assertTrue(
            "diarized labels must be structural",
            result.diarization.all { it.speaker is SpeakerLabel.Them || it.speaker is SpeakerLabel.Remote }
        )
        val liveClose = phases.indexOf("live.close")
        val finalPrepare = phases.indexOf("final.prepare")
        assertTrue("live.close must appear", liveClose >= 0)
        assertTrue("final.prepare must appear", finalPrepare >= 0)
        assertTrue("live must close before final prepares", liveClose < finalPrepare)
        assertFalse("the fixture must not be empty", audio.isEmpty())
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
        const val ARG_VAD = "kiku.vad.model"
        const val ARG_CTC_MODEL = "kiku.live.ctc.model"
        const val ARG_CTC_TOKENS = "kiku.live.ctc.tokens"
        const val ARG_SEGMENTATION = "kiku.diarization.segmentation"
        const val ARG_EMBEDDING = "kiku.diarization.embedding"
    }
}
