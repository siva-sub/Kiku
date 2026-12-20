package com.kiku.app.capture

import com.kiku.app.controller.TapeAudioSource
import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.CaptureReadCursor
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.StreamingAsrSlot
import com.kiku.pipeline.asr.VadChunkClassifier
import com.kiku.pipeline.asr.VadSegmenter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Test the two consumers separately. No wall-clock sleeps, microphone, learned VAD or ASR weights. */
class CaptureClockTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Input(val pcm: ShortArray, val delaySamples: Int) : PcmSource {
        override val stream = Stream.ME
        override val silenced = false
        override var onPlatformStop: ((String) -> Unit)? = null
        val clock = SessionTimebase { now * 62_500L }
        val firstFiveSeconds = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val end = CountDownLatch(1)
        val stop = CountDownLatch(1)
        val cut = pcm.size / 640 * 320
        private var now = 0L
        private var at = 0
        override fun open() = Unit
        override fun start() = Unit
        override fun close() = Unit
        override fun stop() = stop.countDown()
        fun stallReader(samples: Int) { now += samples }

        override fun read(buffer: ShortArray): Int {
            if (at == 80_000) {
                firstFiveSeconds.countDown()
                check(proceed.await(5, TimeUnit.SECONDS))
            }
            if (at == pcm.size) {
                end.countDown()
                check(stop.await(5, TimeUnit.SECONDS))
                // A platform can unblock with PCM after mute/stop. Never retain this private tail.
                buffer.fill(1234)
                return 31
            }
            val n = minOf(buffer.size, pcm.size - at)
            pcm.copyInto(buffer, 0, at, at + n)
            // Late read, then immediate reads of the queued PCM until the source clock catches up.
            now = maxOf(now, at.toLong() + n + if (at == cut) delaySamples else 0)
            at += n
            return n
        }
    }

    private class Probe(length: Int) : StreamingAsrSlot {
        override val displayName = "sample identity probe"
        override val capabilities = AsrCapabilities(streaming = true)
        val received = FloatArray(length)
        var index = 0
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override fun startStream() = Unit
        override fun isEndpoint() = false
        override suspend fun accept(samples: FloatArray): String {
            samples.copyInto(received, index)
            index += samples.size
            return ""
        }
        override suspend fun finishSegment() = ""
        override fun resetStream() = error("unexpected discard")
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
            error("expected live path")
        override fun close() = Unit
    }

    @Test fun `five second model backlog and hundreds of rejected sink blocks lose no tape samples`() = replay(0)
    @Test fun `a sub-block wakeup delay does not cut a hole in continuous PCM`() = replay(304, gap = 0)
    @Test fun `a reader stalled between reads drains queued PCM without shifting the tape`() =
        replay(0, stall = 5_120)
    @Test fun `one upstream delay of 40 ms leaves a 640 sample clock gap`() = replay(640)
    @Test fun `one upstream delay of 320 ms leaves a 5120 sample clock gap`() = replay(5120)
    @Test fun `only the part of a reader stall beyond the reserve is padded`() =
        replay(0, gap = 1_600, stall = 9_600)

    @Test fun `the recorder holds at least half a second without increasing read latency`() {
        assertEquals(320, CaptureAudio.CHUNK_SAMPLES)
        assertEquals(16_000, CaptureAudio.recordBufferBytes(640))
        assertEquals(24_000, CaptureAudio.recordBufferBytes(12_000))
    }

    @Test fun `unavailable silence metadata cannot end capture before speech resumes`() {
        val tail = shortArrayOf(-14, 29, 351)
        val input = Input(ShortArray(160_000) + tail, 0)
        val source = object : PcmSource by input {
            override val silenced: Boolean get() = throw SecurityException("metadata unavailable")
        }
        val events = mutableListOf<Pair<Boolean, Boolean>>()
        val failures = ConcurrentLinkedQueue<Throwable>()
        AlignedPcmTape(tmp.newFile()).use { tape ->
            tape.open()
            val reader = PcmStreamReader(source, input.clock, tape, { _, _, _, _ -> },
                { _, _, _ -> }, { _, silent, platform -> events += silent to platform },
                { _, error -> failures.add(error) })
            input.clock.start()
            input.proceed.countDown()
            reader.start()
            try {
                assertTrue("capture ended during silence", input.end.await(3, TimeUnit.SECONDS))
            } finally {
                reader.stop()
            }
            assertTrue(failures.toString(), failures.isEmpty())
            assertEquals(listOf(true to false, false to false), events)
            assertEquals(input.pcm.size.toLong(), tape.sampleCount())
            assertArrayEquals(AudioLevels.toFloat(tail), TapeAudioSource(tape.path).read(160_000L, tail.size), 0f)
        }
    }

    @Test fun `a late read cannot rejoin a new microphone generation`() {
        val entered = CountDownLatch(1)
        val stopping = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val input = Input(shortArrayOf(1), 0)
        val source = object : PcmSource by input {
            override fun read(buffer: ShortArray): Int {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                return 1
            }
            override fun stop() = stopping.countDown()
        }
        val failures = ConcurrentLinkedQueue<Throwable>()
        AlignedPcmTape(tmp.newFile()).use { tape ->
            tape.open()
            val reader = PcmStreamReader(source, input.clock, tape, { _, _, _, _ -> error("stale data") },
                { _, _, _ -> }, { _, _, _ -> }, { _, error -> failures.add(error) })
            reader.start()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val stop = thread(isDaemon = true) { reader.stop() }
            try {
                assertTrue(stopping.await(1, TimeUnit.SECONDS))
                assertThrows(IllegalStateException::class.java) { reader.start() }
            } finally {
                resume.countDown()
                stop.join(3_000)
            }
            assertFalse(stop.isAlive)
            assertTrue(failures.toString(), failures.isEmpty())
            assertEquals(0L, tape.sampleCount())
        }
    }

    private fun replay(delay: Int, gap: Int = delay, stall: Int = 0) = runBlocking {
        val pcm = ShortArray(208_017) { ((it * 31) % 32_767 + 1).toShort() }
        val input = Input(pcm, delay)
        val expected = pcm.copyOfRange(0, input.cut) + ShortArray(gap) + pcm.copyOfRange(input.cut, pcm.size)
        val slot = Probe(expected.size)
        val pass = LivePass("clock", Stream.ME, slot, VadChunkClassifier { true })
        val segments = mutableListOf<LiveSegment>()
        val tape = AlignedPcmTape(tmp.newFile())
        val view = TapeAudioSource(tape.path)
        val cursor = CaptureReadCursor()
        val blocked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val markers = ConcurrentLinkedQueue<String>()
        val fanout = SampleDispatcher(
            onSamples = { _, _, _ -> blocked.countDown(); check(resume.await(8, TimeUnit.SECONDS)) },
            onDropped = { _, _ -> }, onFailure = { _, error -> failures.add(error) }
        )
        val reader = PcmStreamReader(input, input.clock, tape,
            onChunk = { stream, block, start, _ ->
                fanout.offer(stream, block, start)
                if (start == 0L) check(blocked.await(2, TimeUnit.SECONDS))
                if (start + block.size == input.cut.toLong()) input.stallReader(stall)
            },
            onRms = { _, _, _ -> }, onSilence = { _, _, _ -> },
            onFailure = { _, error -> failures.add(error) }, onTiming = { markers.add(it) }
        )
        suspend fun drain(terminal: Boolean) {
            while (true) {
                val read = cursor.next(view.sampleCount, terminal) ?: break
                val samples = view.read(read.startSample, read.sampleCount)
                assertEquals(read.sampleCount, samples.size)
                segments += pass.accept(samples, read.startSample)
                cursor.advance(read)
            }
        }
        tape.open()
        input.clock.start()
        fanout.start()
        reader.start()
        try {
            assertTrue(input.firstFiveSeconds.await(3, TimeUnit.SECONDS))
            assertEquals(80_000L, view.sampleCount)
            assertEquals(185L, fanout.dropped(Stream.ME))
            pass.begin()
            drain(terminal = false)
            assertEquals(19L * VadSegmenter.CHUNK_SAMPLES, cursor.offset)
            input.proceed.countDown()
            assertTrue(input.end.await(3, TimeUnit.SECONDS))
            assertEquals(586L, fanout.dropped(Stream.ME))
            assertEquals(expected.size.toLong(), view.sampleCount)
            drain(terminal = false)
            assertTrue(cursor.offset < expected.size)
        } finally {
            input.proceed.countDown()
            reader.stop()
            resume.countDown()
            fanout.stop()
            tape.close()
        }
        assertTrue(failures.toString(), failures.isEmpty())
        assertEquals("readClock=ME samples=208017 gaps=${if (gap == 0) 0 else 1} " +
            "gapSamples=$gap maxGapSamples=$gap overlapSkipped=0 afterStopSamples=31", markers.single())
        drain(terminal = true)
        segments += pass.finish()
        assertEquals(expected.size.toLong(), cursor.offset)
        assertEquals(expected.size, slot.index)
        assertArrayEquals(AudioLevels.toFloat(expected), slot.received, 0f)
        assertEquals(listOf(0L, 192_000L), segments.map { it.span.startSample })
        assertEquals(listOf(192_000L, cursor.offset), segments.map { it.span.endSample })
    }
}
