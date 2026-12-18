package com.kiku.pipeline.asr

import com.kiku.core.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferedSpeechWorkerTest {
    private fun line(n: Int) = LiveSegment(SpeechSpan("$n", Stream.ME, n * 96L, n * 96L + 96, 96), "$n")

    @Test
    fun `live reads can proceed while work waits and results commit once in submission order`() = runTest {
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val wake = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        assertTrue(worker.submit { calls += 1; wake.await(); listOf(line(1)) }.isEmpty())
        assertTrue(worker.submit { calls += 2; listOf(line(2)) }.isEmpty())
        testScheduler.runCurrent()
        assertEquals(listOf(1), calls)
        assertTrue(worker.poll().isEmpty())
        wake.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(listOf(line(1), line(2)), worker.poll())
        assertTrue(worker.finish().isEmpty())
    }

    @Test
    fun `full queue applies backpressure without skipping a span`() = runTest {
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler), capacity = 1)
        val wake = CompletableDeferred<Unit>()
        worker.submit { wake.await(); listOf(line(1)) }
        val next = async { worker.submit { listOf(line(2)) } }
        testScheduler.runCurrent()
        assertFalse(next.isCompleted)
        wake.complete(Unit)
        assertEquals(listOf(line(1)), next.await())
        assertEquals(listOf(line(2)), worker.finish())
    }

    @Test
    fun `cancellation joins active job before model teardown and never starts queued speech`() = runTest {
        val history = mutableListOf<Int>()
        val run = launch {
            try {
                coroutineScope {
                    val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
                    worker.submit { try { history += 1; awaitCancellation() } finally { history += 2 } }
                    worker.submit { history += 99; emptyList() }
                    worker.finish()
                }
            } finally { history += 3 }
        }
        testScheduler.runCurrent()
        run.cancelAndJoin()
        assertEquals(listOf(1, 2, 3), history)
    }
}
