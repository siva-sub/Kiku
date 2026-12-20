package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import com.kiku.pipeline.audio.PcmTape
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.SyncFailedException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TapeCheckpointTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Markers : CaptureDiagnostics by NoopDiagnostics {
        val events = LinkedBlockingQueue<String>()
        override fun info(message: String) {
            if (message.startsWith("checkpoint=")) events.add(message)
        }

        fun next(): String? = events.poll(3, TimeUnit.SECONDS)
    }

    /** One nonempty read per start, so checkpointing cannot rely on another audio callback. */
    private class Pulse(override val stream: Stream) : PcmSource {
        val resumed = CountDownLatch(1)
        private var sent = 0
        override val silenced = false
        override var onPlatformStop: ((String) -> Unit)? = null
        private var ready = false
        override fun open() = Unit
        override fun start() { ready = true }
        override fun read(buffer: ShortArray): Int {
            if (!ready) {
                if (sent == 2) resumed.countDown()
                return 0
            }
            sent++
            ready = false
            buffer[0] = if (stream == Stream.ME) 53 else -37
            return 1
        }
        override fun stop() = Unit
        override fun close() = Unit
    }

    @Test
    fun `a session syncs both streams before stop and keeps recording after a pause`() {
        val markers = Markers()
        val mic = Pulse(Stream.ME)
        val remote = Pulse(Stream.THEM)
        val session = CaptureSession(
            "meeting", CaptureTier.PLAYBACK, tmp.newFolder(), "test", mic, { remote },
            AudioFinalizer { _, _, _ -> MuxOutcome(null, "keep PCM") }, SessionTimebase { 0L },
            markers, null, {}, { 0L }
        )
        assertNull(session.open())
        assertNull(session.commit())
        try {
            assertEquals("checkpoint=SYNCED stream=ME", markers.next())
            assertEquals("checkpoint=SYNCED stream=THEM", markers.next())
            session.pause()
            session.resume()
            check(mic.resumed.await(2, TimeUnit.SECONDS) && remote.resumed.await(2, TimeUnit.SECONDS))
        } finally {
            session.stop()
        }
        val result = requireNotNull(session.state().result)
        assertArrayEquals(shortArrayOf(53, 53), PcmTape(requireNotNull(result.micPcm)).read())
        assertArrayEquals(shortArrayOf(-37, -37), PcmTape(requireNotNull(result.remotePcm)).read())
    }

    @Test
    fun `a stalled sync allows appends and leaves their tail due for the next checkpoint`() {
        val markers = Markers()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val caughtUp = CountDownLatch(1)
        val calls = AtomicInteger()
        AlignedPcmTape(tmp.newFile()).use { tape ->
            tape.open()
            tape.append(0, shortArrayOf(3))
            val worker = TapeCheckpoint(tape, null, markers, intervalMs = 10L) { fd ->
                if (calls.incrementAndGet() == 1) {
                    entered.countDown()
                    check(resume.await(5, TimeUnit.SECONDS))
                }
                fd.sync()
                if (calls.get() == 2) caughtUp.countDown()
            }
            worker.use {
                try {
                    assertTrue(entered.await(2, TimeUnit.SECONDS))
                    val append = FutureTask { tape.append(1, shortArrayOf(7, 9)) }
                    Thread(append, "test-tape-append").start()
                    assertEquals(2L, append.get(2, TimeUnit.SECONDS))
                } finally {
                    resume.countDown()
                }
                assertTrue(caughtUp.await(2, TimeUnit.SECONDS))
                assertEquals("checkpoint=SYNCED stream=ME", markers.next())
                assertNull(markers.events.poll(100, TimeUnit.MILLISECONDS))
            }
            assertEquals(2, calls.get())
            assertArrayEquals(shortArrayOf(3, 7, 9), PcmTape(tape.path).read())
        }
    }

    @Test
    fun `failed sync retries without new audio or skipping the other stream`() {
        val markers = Markers()
        val attempts = AtomicInteger()
        AlignedPcmTape(tmp.newFile()).use { mic ->
            AlignedPcmTape(tmp.newFile()).use { remote ->
                mic.open()
                remote.open()
                mic.append(0, shortArrayOf(1))
                remote.append(0, shortArrayOf(2))
                val worker = TapeCheckpoint(mic, remote, markers, intervalMs = 10L) { fd ->
                    if (attempts.incrementAndGet() == 1) throw SyncFailedException("test only")
                    fd.sync()
                }
                worker.use {
                    assertEquals("checkpoint=FAILED stream=ME", markers.next())
                    assertEquals("checkpoint=SYNCED stream=THEM", markers.next())
                    assertEquals("checkpoint=SYNCED stream=ME", markers.next())
                }
                assertEquals(3, attempts.get())
            }
        }
    }
}
