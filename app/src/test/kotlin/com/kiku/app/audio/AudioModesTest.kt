package com.kiku.app.audio

import com.kiku.app.capture.CaptureRequest
import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import com.kiku.pipeline.audio.PcmTape
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class AudioModesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `the personal filter is never inferred from the tier or standard noise suppression`() {
        for (tier in CaptureTier.entries) {
            val copies = meeting()
            val request = CaptureRequest("session", tier)
            val forbidden = { error("Unexpected model") }
            assertFalse(request.personalMic)
            assertNull(request.liveCleanup(copies, forbidden, forbidden, onFailure = forbidden))
            val standard = request.copy(noiseSuppression = true)
            val model = QuarterVolume()
            standard.liveCleanup(copies, { model }, forbidden, onFailure = forbidden)?.close()
            assertTrue(model.closed)
        }
    }

    @Test fun `personal mic replaces standard processing on the microphone only and keeps both originals`() {
        val copies = meeting()
        val me = PcmTape(File(copies.directory, "me.pcm"))
        val them = PcmTape(File(copies.directory, "them.pcm"))
        val mic = shortArrayOf(128, -256, 512)
        val remote = shortArrayOf(-500, 601, -702)
        me.append(mic)
        them.append(remote)
        val request = CaptureRequest("session", CaptureTier.PLAYBACK, noiseSuppression = true, personalMic = true)
        copies.recordSettings(false, request.noiseSuppression, request.personalMic)
        val model = QuarterVolume()
        val live = request.liveCleanup(copies, { error("Standard model also opened") }, { model },
            onFailure = { error("Unexpected failure") })
        requireNotNull(live).use {
            assertTrue(it.update(terminal = true))
            assertEquals(-64 / 32768f, it.read(1, 1).single())
        }
        assertTrue(model.closed)
        val saved = AudioCopies(copies.original)
        assertTrue(saved.versions().personalMic)
        assertEquals(AudioVersion.CLEANED, saved.versions().preferred)
        val channels = requireNotNull(saved.processedChannels())
        assertEquals(128 / 32768f, channels.getValue(Stream.ME).read(2, 1).single())
        assertEquals(601 / 32768f, channels.getValue(Stream.THEM).read(1, 1).single())
        assertArrayEquals(mic, me.read())
        assertArrayEquals(remote, them.read())
        assertEquals("archive", copies.original.readText())
    }

    @Test fun `a failed personal model resumes original speech without publishing a substitute`() {
        val copies = meeting()
        PcmTape(File(copies.directory, "me.pcm")).append(shortArrayOf(512, -768))
        val request = CaptureRequest("session", CaptureTier.MIC_ONLY, personalMic = true)
        copies.recordSettings(false, false, true)
        val model = QuarterVolume(failOnFinish = true)
        var warned = false
        val live = request.liveCleanup(copies, { error("Unexpected standard model") }, { model },
            onFailure = { warned = true })
        requireNotNull(live).use {
            assertTrue(it.update(terminal = true))
            assertEquals(-768 / 32768f, it.read(1, 1).single())
        }
        assertTrue(warned)
        assertTrue(model.closed)
        assertNull(copies.versions().cleaned)
        assertEquals(AudioVersion.ORIGINAL, copies.versions().preferred)
        copies.publish { it.append(shortArrayOf(128, -192), 1) }
        assertEquals(AudioVersion.ORIGINAL, copies.versions().preferred)
    }

    @Test fun `cancelled or failed enhancement cannot alter the recording or its cleaned copy`() {
        val copies = meeting()
        copies.publish { it.append(shortArrayOf(-601, 200), 1) }
        val before = requireNotNull(copies.versions().cleaned).readBytes()
        assertThrows(CancellationException::class.java) {
            copies.publish(checkActive = { throw CancellationException() }, version = AudioVersion.ENHANCED) {
                it.append(shortArrayOf(-341, 113), 1)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            copies.publish(version = AudioVersion.ENHANCED) {
                it.append(shortArrayOf(-199, 521), 1)
                error("model failed")
            }
        }
        assertNull(copies.versions().enhanced)
        assertEquals(listOf("cleaned.wav"), File(copies.directory, "playback").list()?.toList())
        copies.publish(version = AudioVersion.ENHANCED) { it.append(shortArrayOf(-12, 16), 1) }
        val versions = copies.versions()
        assertEquals(listOf(AudioVersion.ORIGINAL, AudioVersion.CLEANED, AudioVersion.ENHANCED), versions.available)
        assertEquals(AudioVersion.ORIGINAL, versions.preferred)
        assertThrows(IllegalStateException::class.java) {
            copies.publish(version = AudioVersion.ENHANCED) { it.append(shortArrayOf(999), 1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            copies.publish(version = AudioVersion.ORIGINAL) { it.append(shortArrayOf(999), 1) }
        }
        assertArrayEquals(before, requireNotNull(versions.cleaned).readBytes())
        assertEquals("archive", copies.original.readText())
    }

    private fun meeting() = AudioCopies(File(temp.newFolder(), "meeting.m4a").apply { writeText("archive") })

    private class QuarterVolume(private val failOnFinish: Boolean = false) : MicDenoiser {
        override var degraded = false
        var closed = false
        override fun process(samples: ShortArray) = ShortArray(samples.size) { (samples[it] / 4).toShort() }
        override fun finish(): ShortArray {
            degraded = failOnFinish
            return ShortArray(0)
        }
        override fun close() { closed = true }
    }
}
