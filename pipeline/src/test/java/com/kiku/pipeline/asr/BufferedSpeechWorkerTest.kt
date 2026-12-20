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

    @Test fun `retired replay cannot reopen a committed turn or race the next decoder`() = runTest {
        val progress = mutableListOf<String>()
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler), capacity = 1,
            liveCapture = true) { progress += it.id }
        val gate = CompletableDeferred<Unit>()
        worker.submit(firstPass = line(1)) { report ->
            report(SpeechProgress("1", 0, "1", SpeechStage.CHECKING))
            gate.await()
            report(SpeechProgress("1", 0, "1", SpeechStage.RETRYING))
            listOf(line(11))
        }
        testScheduler.runCurrent()
        val next = async { worker.submit(firstPass = line(2)) { error("concurrent replay") } }
        testScheduler.runCurrent()
        val passed = next.isCompleted
        gate.complete(Unit)
        testScheduler.runCurrent()
        assertTrue(passed)
        assertEquals(listOf("1", "2"), next.await().map { it.text })
        assertTrue(worker.poll().isEmpty())
        worker.submit(firstPass = line(3)) { report ->
            report(SpeechProgress("3", 0, "3", SpeechStage.CHECKING))
            listOf(line(33))
        }
        assertEquals(listOf(line(33)), worker.finish())
        assertEquals(listOf("1", "3"), progress)
    }

    @Test fun `a stopped recording still verifies the remaining tape in order`() = runTest {
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler), capacity = 1, liveCapture = true)
        val gate = CompletableDeferred<Unit>()
        worker.submit(firstPass = line(1)) { gate.await(); listOf(line(11)) }
        worker.setReadAhead(0, terminal = true)
        val next = async { worker.submit(firstPass = line(2)) { listOf(line(22)) } }
        testScheduler.runCurrent()
        assertFalse(next.isCompleted)
        gate.complete(Unit)
        assertEquals(listOf(line(11)), next.await())
        assertEquals(listOf(line(22)), worker.finish())
    }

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
