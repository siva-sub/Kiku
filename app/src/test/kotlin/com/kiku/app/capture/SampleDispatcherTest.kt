package com.kiku.app.capture

import com.kiku.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The sink is the boundary to VAD/ASR, which is slower than capture. Backpressure is bounded and a full
 * queue is reported, because a dropped syllable must never look like a moment of silence.
 */
class SampleDispatcherTest {

    private fun shorts(vararg values: Int) = ShortArray(values.size) { values[it].toShort() }

    @Test
    fun `chunks arrive in order with their timebase index and are not silently resampled`() {
        val received = mutableListOf<Triple<Stream, FloatArray, Long>>()
        val latch = CountDownLatch(2)
        val dispatcher = SampleDispatcher(
            onSamples = { stream, samples, start ->
                synchronized(received) { received += Triple(stream, samples, start) }
                latch.countDown()
            },
            onDropped = { _, _ -> },
            onFailure = { _, _ -> }
        )
        dispatcher.start()
        dispatcher.offer(Stream.ME, shorts(0, 16_384), 100)
        dispatcher.offer(Stream.ME, shorts(-16_384), 102)
        assertTrue(latch.await(2, TimeUnit.SECONDS))
        dispatcher.stop()

        assertEquals(2, received.size)
        assertEquals(Stream.ME, received[0].first)
        assertEquals(100L, received[0].third)
        assertEquals(0f, received[0].second[0], 0.0001f)
        assertEquals(0.5f, received[0].second[1], 0.0001f)
        assertEquals(-0.5f, received[1].second[0], 0.0001f)
        assertEquals(102L, received[1].third)
    }

    @Test
    fun `a full queue drops the newest chunk and counts it per stream`() {
        val blocked = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val dropped = mutableListOf<Pair<Stream, Long>>()
        val dispatcher = SampleDispatcher(
            capacity = 1,
            onSamples = { _, _, _ ->
                entered.countDown()
                blocked.await(5, TimeUnit.SECONDS)
            },
            onDropped = { stream, count -> synchronized(dropped) { dropped += stream to count } },
            onFailure = { _, _ -> }
        )
        dispatcher.start()
        dispatcher.offer(Stream.THEM, shorts(1), 0)
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        dispatcher.offer(Stream.THEM, shorts(2), 1)
        dispatcher.offer(Stream.THEM, shorts(3), 2)
        blocked.countDown()
        dispatcher.stop()

        assertEquals(1, dropped.size)
        assertEquals(Stream.THEM, dropped[0].first)
        assertEquals(1L, dropped[0].second)
        assertEquals(1L, dispatcher.dropped(Stream.THEM))
        assertEquals(0L, dispatcher.dropped(Stream.ME))
    }

    @Test
    fun `stop drains all 64 admitted blocks including the short tail during a stall`() {
        val ready = CountDownLatch(2)
        val resume = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val received = mutableListOf<Pair<Long, Int>>()
        lateinit var remote: Thread
        val dispatcher = SampleDispatcher(
            onSamples = { stream, samples, start ->
                if (stream == Stream.THEM) {
                    remote = Thread.currentThread()
                    ready.countDown()
                } else {
                    if (start == 0L) {
                        ready.countDown()
                        check(resume.await(5, TimeUnit.SECONDS))
                    }
                    received += start to samples.size
                }
            },
            onDropped = { _, _ -> },
            onFailure = { _, error -> failures.add(error) }
        )
        val chunk = CaptureAudio.CHUNK_SAMPLES
        dispatcher.start()
        dispatcher.offer(Stream.ME, ShortArray(chunk), 0L)
        dispatcher.offer(Stream.THEM, shorts(1), 0L)
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        for (i in 1..63) dispatcher.offer(Stream.ME, ShortArray(chunk), i.toLong() * chunk)
        dispatcher.offer(Stream.ME, ShortArray(17), 64L * chunk)
        dispatcher.offer(Stream.ME, ShortArray(chunk), 64L * chunk + 17)
        val stopping = thread(isDaemon = true) { dispatcher.stop() }
        try {
            // The other worker can exit only once stop has signalled both queues.
            remote.join(1_000)
            assertFalse(remote.isAlive)
        } finally {
            resume.countDown()
            stopping.join(3_000)
        }
        assertFalse(stopping.isAlive)
        assertTrue(failures.toString(), failures.isEmpty())
        assertEquals(1L, dispatcher.dropped(Stream.ME))
        assertEquals(0L, dispatcher.dropped(Stream.THEM))
        assertEquals(64 * chunk + 17, received.sumOf { it.second })
        assertEquals((0..64).map { it.toLong() * chunk }, received.map { it.first })
    }

    @Test
    fun `timeout reports unclaimed backlog apart from the in-flight callback`() {
        val active = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val drops = ConcurrentLinkedQueue<Pair<Stream, Long>>()
        val starts = ConcurrentLinkedQueue<Long>()
        lateinit var worker: Thread
        val dispatcher = SampleDispatcher(
            capacity = 2,
            onSamples = { _, _, start ->
                worker = Thread.currentThread()
                starts.add(start)
                active.countDown()
                try {
                    check(release.await(6, TimeUnit.SECONDS))
                } catch (_: InterruptedException) {
                    // A sink may finish late, even after the dispatcher's timeout interrupt.
                    check(release.await(6, TimeUnit.SECONDS))
                }
            },
            onDropped = { stream, count -> drops.add(stream to count) },
            onFailure = { _, error -> failures.add(error) }
        )
        dispatcher.start()
        dispatcher.offer(Stream.THEM, shorts(1), 0L)
        assertTrue(active.await(2, TimeUnit.SECONDS))
        repeat(3) { dispatcher.offer(Stream.THEM, shorts(2), it + 1L) }
        try {
            dispatcher.stop()
            dispatcher.stop()
            assertTrue(worker.isAlive)
            assertEquals("audio dispatcher worker did not stop", failures.single().message)
            assertEquals(listOf(Stream.THEM to 1L, Stream.THEM to 3L), drops.toList())
            dispatcher.offer(Stream.ME, shorts(3), 0L)
            assertEquals(1L, dispatcher.dropped(Stream.ME))
        } finally {
            release.countDown()
            worker.join(1_000)
        }
        assertFalse(worker.isAlive)
        assertEquals(listOf(0L), starts.toList())
        assertEquals(3L, dispatcher.dropped(Stream.THEM))
    }

    @Test
    fun `racing offers are either delivered once or counted after shutdown`() {
        repeat(16) {
            val received = ConcurrentLinkedQueue<Long>()
            val ready = CountDownLatch(1)
            val failures = ConcurrentLinkedQueue<Throwable>()
            val dispatcher = SampleDispatcher(
                capacity = 8,
                onSamples = { _, _, start -> received.add(start) },
                onDropped = { _, _ -> },
                onFailure = { _, error -> failures.add(error) }
            )
            dispatcher.start()
            val producer = thread(isDaemon = true) {
                repeat(128) { n ->
                    dispatcher.offer(Stream.ME, shorts(n), n.toLong())
                    if (n == 0) ready.countDown()
                }
            }
            assertTrue(ready.await(2, TimeUnit.SECONDS))
            dispatcher.stop()
            producer.join(1_000)
            assertFalse(producer.isAlive)
            assertTrue(failures.toString(), failures.isEmpty())
            assertEquals(0L, received.first())
            assertEquals(received.toSortedSet().toList(), received.toList())
            assertEquals(128L, received.size + dispatcher.dropped(Stream.ME))
        }
    }

    @Test
    fun `a throwing sink is reported once and the worker keeps draining`() {
        val received = CountDownLatch(2)
        var failures = 0
        val dispatcher = SampleDispatcher(
            onSamples = { _, _, _ ->
                received.countDown()
                throw IllegalStateException("consumer failed")
            },
            onDropped = { _, _ -> },
            onFailure = { _, _ -> synchronized(this) { failures++ } }
        )
        dispatcher.start()
        dispatcher.offer(Stream.ME, shorts(1), 0)
        dispatcher.offer(Stream.ME, shorts(2), 1)
        assertTrue(received.await(2, TimeUnit.SECONDS))
        dispatcher.stop()
        assertEquals(2, failures)
    }
}
