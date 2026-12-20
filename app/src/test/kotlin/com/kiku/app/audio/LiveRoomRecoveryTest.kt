package com.kiku.app.audio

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
import kotlin.random.Random

class LiveRoomRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `only complete hops go live and both passes and stereo playback match saved recovery`() {
        val random = Random(433)
        val phone = ShortArray(49_357) { random.nextInt(-14000, 14000).toShort() }
        val mic = ShortArray(48_011) { i ->
            (phone.getOrElse(i - 1227) { 0 } / 2 + random.nextInt(-200, 200)).toShort()
        }
        val offline = meeting()
        PcmTape(offline.micTape).append(mic)
        PcmTape(offline.phoneTape).append(phone)
        offline.recoverRoom()
        val recovered = requireNotNull(offline.processedChannels(AudioVersion.ROOM)).getValue(Stream.ME)
        val copies = meeting()
        val me = PcmTape(copies.micTape)
        val them = PcmTape(copies.phoneTape)
        val input: LiveAudioInput = LiveRoomRecovery(copies, onFailure = { error("Unexpected failure") })
        input.use { live ->
            assertFalse(live.update(false))
            assertEquals(0L, live.sampleCount)
            var start = 0
            for (end in listOf(5620, 12_799, 12_800, 18_121, 23_001, 28_711, 33_200, 39_111, 44_731, mic.size)) {
                me.append(mic.copyOfRange(start, end))
                them.append(phone.copyOfRange(start, end))
                assertFalse(live.update(false))
                val available = (end / 6400 - 1).coerceAtLeast(0) * 6400
                assertEquals(available.toLong(), live.sampleCount)
                assertArrayEquals(recovered.read(0, available), live.read(0, mic.size), 0f)
                assertNull(copies.versions().room)
                start = end
            }
            them.append(phone.copyOfRange(start, phone.size))
            assertTrue((1..3).any { live.update(true) })
            assertTrue(live.update(true))
            assertEquals(mic.size.toLong(), live.sampleCount)
            assertArrayEquals(recovered.read(0, mic.size), live.read(0, phone.size), 0f)
            assertArrayEquals(recovered.read(6391, 294), live.read(6391, 294), 0f)
        }
        assertEquals(AudioVersion.ORIGINAL, copies.versions().preferred)
        val expected = requireNotNull(offline.versions().room).readBytes()
        assertArrayEquals(expected, requireNotNull(copies.versions().room).readBytes())
        assertArrayEquals(mic, me.read())
        assertArrayEquals(phone, them.read())
        assertEquals("archive", copies.original.readText())
        assertNoPending(copies)
    }

    @Test fun `a late reference gets a bounded grace period then the microphone advances independently`() {
        val copies = meeting()
        val mic = PcmTape(copies.micTape)
        val phone = PcmTape(copies.phoneTape)
        val input = ShortArray(12_800) { (it - 938).toShort() }
        LiveRoomRecovery(copies, onFailure = { error("Unexpected failure") }).use { live ->
            mic.append(input)
            phone.append(input, input.size - 1)
            assertFalse(live.update(false))
            assertEquals(0L, live.sampleCount)
            phone.append(shortArrayOf(input.last()))
            assertFalse(live.update(false))
            assertEquals(6400L, live.sampleCount)
            mic.append(input, 9600)
            assertFalse(live.update(false))
            assertEquals(12_800L, live.sampleCount)
        }
        assertNoPending(copies)
        assertNull(copies.versions().room)
    }

    @Test fun `phone arriving after a committed hop cannot change that hop on publication`() {
        val copies = meeting()
        val random = Random(557)
        val phone = ShortArray(25_600) { random.nextInt(-13000, 13000).toShort() }
        val mic = ShortArray(phone.size) { (phone[it] / 2 + random.nextInt(-250, 250)).toShort() }
        PcmTape(copies.micTape).append(mic)
        val early = FloatArray(6400) { mic[it] / 32768f }
        LiveRoomRecovery(copies, onFailure = { error("Unexpected failure") }).use { live ->
            assertFalse(live.update(false))
            assertArrayEquals(early, live.read(0, early.size), 0f)
            PcmTape(copies.phoneTape).append(phone)
            assertTrue((1..3).any { live.update(true) })
            assertArrayEquals(early, live.read(0, early.size), 0f)
        }
        val playback = requireNotNull(copies.processedChannels(AudioVersion.ROOM))
        assertArrayEquals(early, playback.getValue(Stream.ME).read(0, early.size), 0f)
        val reference = playback.getValue(Stream.THEM).read(0, phone.size)
        assertArrayEquals(FloatArray(phone.size) { phone[it] / 32768f }, reference, 0f)
    }

    @Test fun `no phone tape never blocks live mic or publishes a false recovery`() {
        val copies = meeting()
        val mic = ShortArray(21_731) { (712 - it).toShort() }
        PcmTape(copies.micTape).append(mic)
        var failures = 0
        LiveRoomRecovery(copies, onFailure = { failures++ }).use { live ->
            assertFalse(live.update(false))
            assertEquals(6400L, live.sampleCount)
            assertFalse(live.update(false))
            assertEquals(12_800L, live.sampleCount)
            assertTrue((1..3).any { live.update(true) })
            assertTrue(live.update(true))
            assertEquals(mic.size.toLong(), live.sampleCount)
            assertArrayEquals(FloatArray(mic.size) { mic[it] / 32768f }, live.read(0, mic.size), 0f)
        }
        assertEquals(1, failures)
        assertNull(copies.versions().room)
        assertNoPending(copies)
    }

    @Test fun `terminal polling drains short exact and partial tails and pads only the shorter phone`() {
        for (frames in listOf(3, 6400, 12_799, 12_800, 12_801, 32_001)) {
            val copies = meeting()
            val mic = ShortArray(frames) { (127 - it).toShort() }
            PcmTape(copies.micTape).append(mic)
            PcmTape(copies.phoneTape).append(shortArrayOf(391))
            LiveRoomRecovery(copies, onFailure = { error("Unexpected failure") }).use { live ->
                for (start in mic.indices step 6400) {
                    val end = minOf(frames, start + 6400)
                    assertEquals(end == frames, live.update(true))
                    assertEquals(end.toLong(), live.sampleCount)
                }
                assertEquals(mic.last() / 32768f, live.read(frames - 1L, 2).single())
            }
            val streams = requireNotNull(copies.processedChannels(AudioVersion.ROOM))
            assertEquals(frames.toLong(), streams.getValue(Stream.THEM).sampleCount)
            assertEquals(391 / 32768f, streams.getValue(Stream.THEM).read(0, 1).single())
            assertEquals(0f, streams.getValue(Stream.THEM).read(frames - 1L, 1).single())
        }
    }

    @Test fun `unavailable work storage resumes growing originals and reports only once`() {
        val copies = meeting()
        File(copies.directory, "playback").writeText("unavailable")
        val mic = PcmTape(copies.micTape)
        val samples = ShortArray(13_056) { (it - 827).toShort() }
        mic.append(samples)
        PcmTape(copies.phoneTape).append(samples)
        var failures = 0
        LiveRoomRecovery(copies, onFailure = { failures++ }).use { live ->
            assertFalse(live.update(false))
            assertEquals(samples.size.toLong(), live.sampleCount)
            mic.append(shortArrayOf(-1124))
            assertTrue(live.update(true))
            assertEquals(-1124 / 32768f, live.read(samples.size.toLong(), 1).single())
        }
        assertEquals(1, failures)
        assertNull(copies.versions().room)
    }

    @Test fun `lost work while waiting for the next hop cannot shrink the live read cursor`() {
        val copies = meeting()
        val mic = ShortArray(12_800) { (it - 1381).toShort() }
        PcmTape(copies.micTape).append(mic)
        PcmTape(copies.phoneTape).append(mic)
        var failures = 0
        LiveRoomRecovery(copies, onFailure = { failures++ }).use { live ->
            assertFalse(live.update(false))
            assertEquals(6400L, live.sampleCount)
            val pending = File(copies.directory, "playback").listFiles().orEmpty().single()
            assertEquals("part", pending.extension)
            pending.writeBytes(byteArrayOf(15, 38))
            assertFalse(live.update(false))
            assertEquals(mic.size.toLong(), live.sampleCount)
            assertEquals(mic[6400] / 32768f, live.read(6400, 1).single())
            assertTrue(live.update(true))
        }
        assertEquals(1, failures)
        assertNull(copies.versions().room)
        assertNoPending(copies)
    }

    @Test fun `cancellation after live output discards work instead of being reported as a failure`() {
        val copies = meeting()
        val input = ShortArray(12_801) { (it - 817).toShort() }
        PcmTape(copies.micTape).append(input)
        PcmTape(copies.phoneTape).append(input)
        var cancelled = false
        var warned = false
        val live = LiveRoomRecovery(copies, onFailure = { warned = true }, checkActive = {
            if (cancelled) throw CancellationException()
        })
        assertThrows(CancellationException::class.java) {
            live.use {
                assertFalse(it.update(false))
                assertTrue(it.sampleCount > 0)
                cancelled = true
                it.update(true)
            }
        }
        live.close()
        assertFalse(warned)
        assertNoPending(copies)
        assertNull(copies.versions().room)
        assertArrayEquals(input, PcmTape(copies.micTape).read())
    }

    private fun meeting() = AudioCopies(File(temp.newFolder(), "meeting.m4a").apply { writeText("archive") })

    private fun assertNoPending(copies: AudioCopies) {
        assertTrue(File(copies.directory, "playback").listFiles().orEmpty().none { it.extension == "part" })
    }
}
