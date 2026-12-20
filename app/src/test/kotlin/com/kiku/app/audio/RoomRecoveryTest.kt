package com.kiku.app.audio

import com.kiku.app.controller.retainedChannels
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CancellationException
import kotlin.random.Random

class RoomRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `room recovery is a separate stereo choice for explicit local replay only`() {
        val copies = meeting()
        val mic = PcmTape(File(copies.directory, "me.pcm"))
        val phone = PcmTape(File(copies.directory, "them.pcm"))
        mic.append(shortArrayOf(1024, 256))
        phone.append(shortArrayOf(512, -512))
        val room = AudioVersion.ROOM
        assertEquals("Room recovery", room.label)
        assertNull(copies.versions().file(room))
        copies.publish(version = room) { it.append(shortArrayOf(-80, 512, 128, -512), 2) }
        val saved = AudioCopies(copies.original).versions()
        assertEquals(listOf(AudioVersion.ORIGINAL, room), saved.available)
        assertEquals(AudioVersion.ORIGINAL, saved.preferred)
        val implicit = requireNotNull(retainedChannels(copies.directory, CaptureTier.PLAYBACK))
        assertEquals(256 / 32768f, implicit.getValue(Stream.ME).read(1, 1).single())
        val explicit = requireNotNull(retainedChannels(copies.directory, CaptureTier.PLAYBACK, version = room))
        assertEquals(listOf(Stream.THEM, Stream.ME), explicit.keys.toList())
        assertEquals(128 / 32768f, explicit.getValue(Stream.ME).read(1, 1).single())
        assertEquals(-512 / 32768f, explicit.getValue(Stream.THEM).read(1, 1).single())
        requireNotNull(saved.file(room)).writeText("truncated")
        assertThrows(IllegalStateException::class.java) {
            retainedChannels(copies.directory, CaptureTier.PLAYBACK, version = room)
        }
    }

    @Test fun `only two complete original tapes can enable recovery`() {
        val copies = meeting()
        val mic = PcmTape(File(copies.directory, "me.pcm"))
        val phone = PcmTape(File(copies.directory, "them.pcm"))
        assertFalse(copies.versions().canRecoverRoom)
        mic.append(shortArrayOf(1024, -1024))
        assertFalse(copies.versions().canRecoverRoom)
        phone.file.createNewFile()
        assertFalse(copies.versions().canRecoverRoom)
        phone.file.writeBytes(byteArrayOf(5, -4, 3))
        assertFalse(copies.versions().canRecoverRoom)
        assertThrows(IllegalStateException::class.java) { copies.recoverRoom() }
        Files.delete(phone.file.toPath())
        val unrelated = temp.newFile().apply { writeText("file") }
        Files.createSymbolicLink(phone.file.toPath(), unrelated.toPath())
        assertFalse(copies.versions().canRecoverRoom)
        assertThrows(IllegalStateException::class.java) { copies.recoverRoom() }
        assertEquals("file", unrelated.readText())
        Files.delete(phone.file.toPath())
        phone.append(shortArrayOf(-45, 26))
        assertTrue(copies.versions().canRecoverRoom)
        Files.createSymbolicLink(File(copies.directory, "playback").toPath(), temp.newFolder().toPath())
        assertFalse(copies.versions().canRecoverRoom)
        assertThrows(IllegalStateException::class.java) { copies.recoverRoom() }
    }

    @Test fun `a recovered copy removes phone leakage without shifting or replacing either tape`() {
        val copies = meeting()
        val mic = PcmTape(File(copies.directory, "me.pcm"))
        val phone = PcmTape(File(copies.directory, "them.pcm"))
        val random = Random(1)
        val reference = ShortArray(48_257) { random.nextInt(-14000, 14000).toShort() }
        val recorded = ShortArray(48_011) { i ->
            (reference.getOrElse(i - 1280) { 0 } / 2 + random.nextInt(-300, 300)).toShort()
        }
        mic.append(recorded)
        phone.append(reference)
        copies.recordSettings(false, true)
        copies.publish { it.append(shortArrayOf(312, 578), 2) }
        copies.publish(version = AudioVersion.ENHANCED) { it.append(shortArrayOf(825, -93), 2) }
        val clean = requireNotNull(copies.versions().cleaned).readBytes()
        val enhanced = requireNotNull(copies.versions().enhanced).readBytes()
        val progress = mutableListOf<Int>()
        copies.recoverRoom { progress.add(it) }
        assertTrue(progress.size > 1 && progress.all { it in 0..99 } && progress == progress.sorted())
        val versions = copies.versions()
        assertEquals(AudioVersion.entries, versions.available)
        assertEquals(AudioVersion.CLEANED, versions.preferred)
        val room = requireNotNull(versions.room)
        assertEquals(44L + 4 * reference.size, room.length())
        val data = ByteBuffer.wrap(room.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val left = ShortArray(reference.size) { data.getShort(44 + 4 * it) }
        val right = ShortArray(reference.size) { data.getShort(46 + 4 * it) }
        assertArrayEquals(reference, right)
        assertTrue(left.any { it.toInt() != 0 })
        assertTrue(left.sumOf { it.toLong() * it } < recorded.sumOf { it.toLong() * it } / 2)
        assertTrue(left.drop(recorded.size).all { it.toInt() == 0 })
        assertArrayEquals(recorded, mic.read())
        assertArrayEquals(reference, phone.read())
        assertArrayEquals(clean, requireNotNull(versions.cleaned).readBytes())
        assertArrayEquals(enhanced, requireNotNull(versions.enhanced).readBytes())
        assertEquals("archive", copies.original.readText())
    }

    @Test fun `recovery preserves a longer microphone and pads only the missing phone tail`() {
        val copies = meeting()
        PcmTape(File(copies.directory, "me.pcm")).append(shortArrayOf(512, -80, 1024))
        PcmTape(File(copies.directory, "them.pcm")).append(shortArrayOf(-512))
        copies.recoverRoom()
        val channels = requireNotNull(copies.processedChannels(AudioVersion.ROOM))
        assertEquals(1024 / 32768f, channels.getValue(Stream.ME).read(2, 1).single())
        assertEquals(0f, channels.getValue(Stream.THEM).read(2, 1).single())
    }

    @Test fun `recovery refuses redirected outputs and never replaces a successful copy`() {
        val copies = meeting()
        PcmTape(File(copies.directory, "me.pcm")).append(shortArrayOf(91, -29))
        PcmTape(File(copies.directory, "them.pcm")).append(shortArrayOf(-607, 131))
        val destination = File(copies.directory, "playback").apply { mkdir() }
        val room = File(destination, "room.wav")
        Files.createSymbolicLink(room.toPath(), copies.original.toPath())
        assertFalse(copies.versions().canRecoverRoom)
        assertThrows(IllegalStateException::class.java) { copies.recoverRoom() }
        assertEquals("archive", copies.original.readText())
        Files.delete(room.toPath())
        assertThrows(IllegalStateException::class.java) {
            copies.publish(version = AudioVersion.ROOM) { it.append(shortArrayOf(1, 2, 3, 4), 1) }
        }
        assertThrows(IllegalStateException::class.java) {
            copies.publish(version = AudioVersion.ROOM) { it.append(shortArrayOf(1, 2), 2) }
        }
        assertTrue(destination.listFiles().orEmpty().isEmpty())
        copies.recoverRoom()
        val before = room.readBytes()
        assertThrows(IllegalStateException::class.java) { copies.recoverRoom() }
        assertArrayEquals(before, room.readBytes())
    }

    @Test fun `cancellation and tape changes discard unfinished recovery without touching other copies`() {
        val copies = meeting()
        val mic = PcmTape(File(copies.directory, "me.pcm"))
        val phone = PcmTape(File(copies.directory, "them.pcm"))
        mic.append(ShortArray(25_601) { (it - 9000).toShort() })
        phone.append(shortArrayOf(-17, 128))
        copies.publish { it.append(shortArrayOf(22, -17), 2) }
        var cancelled = false
        assertThrows(CancellationException::class.java) {
            copies.recoverRoom(checkActive = { if (cancelled) throw CancellationException() }) { cancelled = true }
        }
        assertTrue(cancelled)
        assertThrows(IllegalStateException::class.java) {
            copies.recoverRoom { phone.append(shortArrayOf(425)) }
        }
        assertEquals(listOf("cleaned.wav"), File(copies.directory, "playback").list()?.toList())
        assertNull(copies.versions().room)
    }

    private fun meeting() = AudioCopies(File(temp.newFolder(), "meeting.m4a").apply { writeText("archive") })
}
