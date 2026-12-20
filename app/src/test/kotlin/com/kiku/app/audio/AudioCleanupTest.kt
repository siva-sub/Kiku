package com.kiku.app.audio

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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CancellationException

class AudioCleanupTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `live and final speech use suppressed mic at original indices while remote and originals stay intact`() {
        val folder = temp.newFolder()
        val original = File(folder, "meeting.m4a").apply { writeText("archive") }
        val me = PcmTape(File(folder, "me.pcm"))
        val them = PcmTape(File(folder, "them.pcm"))
        val mic = ShortArray(9207) { (it - 7000).toShort() }
        val remote = ShortArray(10317) { (it * 3).toShort() }
        me.append(mic, 7000)
        them.append(remote)
        val copies = AudioCopies(original)
        copies.recordSettings(communicationEffects = true, noiseSuppression = true)
        LiveMicCleanup(copies, HalfVolume(), onFailure = { error("unexpected failure") }).use { live ->
            assertFalse(live.update(terminal = false))
            val count = live.sampleCount.toInt()
            assertTrue(count in 1..7000)
            assertEquals(mic[0] / 2 / 32768f, live.read(0, 1).single(), 0f)
            assertNull(copies.versions().cleaned)
            me.append(mic.copyOfRange(7000, mic.size))
            assertTrue((1..10).any { live.update(terminal = true) })
            assertEquals(mic.size.toLong(), live.sampleCount)
            assertEquals(mic.last() / 2 / 32768f, live.read(mic.lastIndex.toLong(), 1).single(), 0f)
        }
        val versions = AudioCopies(original).versions()
        assertTrue(versions.communicationEffects)
        assertTrue(versions.useCleaned)
        val clean = requireNotNull(versions.cleaned)
        assertEquals("wav", clean.extension)
        assertTrue(clean.parentFile != folder)
        val payload = ByteBuffer.wrap(clean.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16000, payload.getInt(24))
        assertEquals(2, payload.getShort(22).toInt())
        assertEquals(remote.size * 4, payload.getInt(40))
        for (i in remote.indices) {
            assertEquals(mic.getOrElse(i) { 0 } / 2, payload.getShort(44 + i * 4).toInt())
            assertEquals(remote[i], payload.getShort(46 + i * 4))
        }
        assertArrayEquals(mic, me.read())
        assertArrayEquals(remote, them.read())
        assertEquals("archive", original.readText())
    }

    @Test
    fun `interrupted cleanup never selects partial audio or overwrites a prior copy`() {
        val original = temp.newFile("existing.wav").apply { writeText("saved") }
        val copies = AudioCopies(original)
        assertFalse(copies.versions().useCleaned)
        assertNull(copies.versions().cleaned)
        assertThrows(CancellationException::class.java) {
            copies.publish { wav ->
                wav.append(shortArrayOf(127, -341), 1)
                throw CancellationException()
            }
        }
        assertNull(copies.versions().cleaned)
        copies.publish { it.append(shortArrayOf(53, -149), 1) }
        val cleaned = requireNotNull(copies.versions().cleaned)
        val saved = cleaned.readBytes()
        assertFalse(copies.versions().useCleaned)
        assertThrows(IllegalStateException::class.java) { copies.publish { } }
        assertArrayEquals(saved, cleaned.readBytes())
        assertEquals("saved", original.readText())
    }

    @Test
    fun `capture off creates no second audio and is distinct from a legacy unknown preset`() {
        val root = temp.newFolder()
        val original = File(root, "meeting.m4a").apply { writeText("audio") }
        PcmTape(File(root, "me.pcm")).append(shortArrayOf(512, -17))
        val copies = AudioCopies(original)
        assertTrue(copies.versions().legacyCapture)
        copies.recordSettings(communicationEffects = false, noiseSuppression = false)
        val current = copies.versions()
        assertFalse(current.legacyCapture)
        assertFalse(current.communicationEffects)
        assertFalse(current.useCleaned)
        assertNull(current.cleaned)
        assertFalse(File(root, "playback").exists())
    }

    @Test
    fun `scarce storage releases the optional tape and continues with all original samples`() {
        val folder = temp.newFolder()
        val original = File(folder, "meeting.m4a").apply { writeText("archive") }
        val mic = PcmTape(File(folder, "me.pcm"))
        val input = ShortArray(58_000) { ((it % 8192) - 4096).toShort() }
        mic.append(input)
        var space = Long.MAX_VALUE
        var warned = false
        LiveMicCleanup(AudioCopies(original), HalfVolume(), onFailure = { warned = true },
            freeBytes = { space }).use { live ->
            live.update(false)
            assertTrue(live.sampleCount > 0)
            space = 0L
            repeat(16) { live.update(false) }
            assertTrue(warned)
            assertTrue(live.update(true))
            assertEquals(input.size.toLong(), live.sampleCount)
            assertEquals(input.last() / 32768f, live.read(input.lastIndex.toLong(), 1).single(), 0f)
            assertTrue(File(folder, "playback").listFiles().orEmpty().isEmpty())
        }
        assertArrayEquals(input, mic.read())
    }

    @Test
    fun `a redirected derivative folder cannot write to another session`() {
        val folder = temp.newFolder()
        val other = temp.newFolder()
        val copies = AudioCopies(File(folder, "meeting.m4a").apply { writeText("recording") })
        Files.createSymbolicLink(File(folder, "playback").toPath(), other.toPath())
        assertThrows(IllegalStateException::class.java) {
            copies.publish { it.append(shortArrayOf(256, -123), 1) }
        }
        assertTrue(other.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `an unavailable work file falls back to original speech without failing the recording`() {
        val folder = temp.newFolder()
        val original = File(folder, "meeting.m4a").apply { writeText("archive") }
        val me = PcmTape(File(folder, "me.pcm"))
        me.append(shortArrayOf(-12345, 5432))
        File(folder, "playback").writeText("not a directory")
        var warned = false
        LiveMicCleanup(AudioCopies(original), HalfVolume(), onFailure = { warned = true }).use { live ->
            assertTrue(live.update(terminal = true))
            assertTrue(warned)
            assertEquals(2L, live.sampleCount)
            assertEquals(-12345 / 32768f, live.read(0, 1).single(), 0f)
        }
    }

    private class HalfVolume : MicDenoiser {
        override fun process(samples: ShortArray) = ShortArray(samples.size) { (samples[it] / 2).toShort() }
        override fun finish() = ShortArray(0)
    }
}
