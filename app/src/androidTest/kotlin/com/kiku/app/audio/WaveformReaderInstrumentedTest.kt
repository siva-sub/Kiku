package com.kiku.app.audio

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.BuildConfig
import com.kiku.app.capture.M4aMuxer
import com.kiku.app.files.AudioImport
import com.kiku.pipeline.audio.PcmTape
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/** Stage the same public speech WAV as check_offline_phone.py. Never use meeting files. */
@RunWith(AndroidJUnit4::class)
class WaveformReaderInstrumentedTest {
    @Test
    fun seekingMatchesTheSameRegionOfTheWavAndTheSavedAac() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File(context.filesDir, "public-en.wav")
        assumeTrue("Stage the verified English fixture in files/public-en.wav", wav.isFile)
        val sha = MessageDigest.getInstance("SHA-256").digest(wav.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f", sha)
        verifySeek(wav)
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "waveform-").toFile()
        val tape = File(dir, "sample.pcm")
        val encoded = File(dir, "sample.m4a")
        try {
            AudioImport(context).decode(Uri.fromFile(wav), tape) {}
            val result = M4aMuxer().finalizeAudio(PcmTape(tape), null, encoded)
            assertNull(result.failureReason)
            verifySeek(encoded)
            val digest = MessageDigest.getInstance("SHA-256")
            val before = digest.digest(encoded.readBytes())
            val versions = cleanSavedAudio(context, encoded) { value -> assertTrue(value in 0..99) }
            assertFalse(versions.useCleaned)
            assertTrue(before.contentEquals(digest.digest(encoded.readBytes())))
            val cleaned = requireNotNull(versions.cleaned)
            verifySeek(cleaned)
            val encodedClip = requireNotNull(readClip16k(encoded, 2000, 4000))
            val cleanedClip = requireNotNull(readClip16k(cleaned, 2000, 4000))
            val aligned = encodedClip.indices.sumOf { encodedClip[it].toDouble() * cleanedClip[it] }
            val originalPower = encodedClip.sumOf { it.toDouble() * it }
            assertTrue(aligned > 0.35 * originalPower)
            if (BuildConfig.AUDIO_QUALITY) {
                val cleanHash = digest.digest(cleaned.readBytes())
                val alternatives = cleanSavedAudio(context, encoded, AudioVersion.ENHANCED) { assertTrue(it in 0..99) }
                val enhanced = requireNotNull(alternatives.enhanced)
                verifySeek(enhanced)
                assertEquals(cleaned.length(), enhanced.length())
                assertTrue(before.contentEquals(digest.digest(encoded.readBytes())))
                assertTrue(cleanHash.contentEquals(digest.digest(cleaned.readBytes())))
                assertFalse(cleanHash.contentEquals(digest.digest(enhanced.readBytes())))
                assertEquals(AudioVersion.ORIGINAL, alternatives.preferred)
            }
            // Exercise a final partial AAC frame and the last delayed codec buffers as well as a middle seek.
            val decoded = AudioImport(context).decode(Uri.fromFile(encoded), File(dir, "roundtrip.pcm")) {}
            val sourceMs = tape.length() / 32
            assertTrue(abs(decoded.durationMs - sourceMs) <= 200L)
        } finally {
            encoded.delete()
            File(dir, "roundtrip.pcm").delete()
            File(dir, "playback").deleteRecursively()
            tape.delete()
            dir.delete()
        }
    }

    private suspend fun verifySeek(file: File) {
        val pcm = requireNotNull(readClip16k(file, 2_000, 4_000))
        assertEquals(32_000, pcm.size)
        assertTrue(pcm.all { it.isFinite() && it in -1f..1f } && pcm.any { abs(it) > .01f })
        assertNull(readClip16k(file, 0, 30_001))
        val whole = requireNotNull(readWaveform(file, 0, 5000, 100))
        val part = requireNotNull(readWaveform(file, 2000, 4000, 40))
        assertEquals(100, whole.size)
        assertEquals(40, part.size)
        assertTrue(part.all { it.isFinite() && it in 0f..1f })
        assertEquals(1f, part.max(), .0001f)
        assertTrue(part.distinct().size > 5)
        val expected = whole.copyOfRange(40, 80)
        val peak = expected.max()
        // AAC may round the first timestamp after seeking; compare mean error, not bit identity.
        assertTrue(part.indices.map { abs(part[it] - expected[it] / peak) }.average() < .08)
        assertNull(readWaveform(file, 100_000, 101_000, 8))
    }
}
