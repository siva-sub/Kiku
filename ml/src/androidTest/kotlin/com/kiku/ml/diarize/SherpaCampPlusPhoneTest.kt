package com.kiku.ml.diarize

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.k2fsa.sherpa.onnx.WaveReader
import com.kiku.core.SpeakerId
import com.kiku.pipeline.speaker.SpeakerMatching
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Optional local fixtures: the Sherpa ZH/EN advanced graph and three clean, consented mono 16 kHz WAVs.
 * A speaks English for at least six seconds and Mandarin for three. B is a different Mandarin speaker.
 * Nothing is generated, downloaded or logged; this tests a single pair, not accuracy in the field.
 */
@RunWith(AndroidJUnit4::class)
class SherpaCampPlusPhoneTest {
    @Test
    fun englishEnrolmentRanksTheSameMandarinSpeakerAboveAnImpostor() = runBlocking {
        val root = File("/data/local/tmp/campplus")
        val model = File(root, "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx")
        val english = File(root, "a-en.wav")
        val mandarin = File(root, "a-zh.wav")
        val other = File(root, "b-zh.wav")
        assumeTrue("CAM++ fixtures not provisioned", listOf(model, english, mandarin, other).all { it.isFile })
        val identifier = SherpaCampPlus(model, "campplus-zh-en-v1")
        try {
            identifier.prepare({}, {})
            val takes = speech(english, 6)
            val segments = listOf(takes.copyOfRange(0, 48_000), takes.copyOfRange(48_000, 96_000))
            val print = identifier.enrol(SpeakerId("a"), segments, identifier.modelId, 0L)
            assertEquals(identifier.modelId, print.modelId)
            assertEquals(2, print.segmentCount)
            val same = identifier.embed(speech(mandarin, 3))
            val different = identifier.embed(speech(other, 3))
            for (vector in listOf(print.embedding, same, different)) {
                assertEquals(192, vector.size)
                assertEquals(1.0, vector.sumOf { it.toDouble() * it }, 1e-5)
            }
            val genuine = SpeakerMatching.cosine(print.embedding, same)
            val impostor = SpeakerMatching.cosine(print.embedding, different)
            assertTrue(genuine > impostor)
        } finally {
            identifier.close()
        }
    }

    private fun speech(file: File, seconds: Int): FloatArray {
        val wave = WaveReader.readWave(file.absolutePath)
        require(wave.sampleRate == 16_000 && wave.samples.size >= seconds * 16_000)
        return wave.samples.copyOf(seconds * 16_000)
    }
}
