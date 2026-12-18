@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.kiku.app.controller

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ReaderNotesSaverTest {

    private fun TestScope.saver(
        write: suspend (String, String) -> Unit,
        onFailure: (Throwable) -> Unit = {}
    ) = ReaderNotesSaver(
        scope = backgroundScope,
        write = write,
        onFailure = onFailure,
        dispatcher = StandardTestDispatcher(testScheduler)
    )

    @Test
    fun `typing in two meetings saves both independently`() = runTest {
        val writes = mutableListOf<Pair<String, String>>()
        val saver = saver(write = { sessionId, text -> writes += sessionId to text })

        saver.save("meeting-a", "first a")
        saver.save("meeting-b", "first b")

        assertEquals("first a", saver.pendingText("meeting-a"))
        assertEquals("first b", saver.pendingText("meeting-b"))
        advanceTimeBy(349)
        runCurrent()
        assertTrue(writes.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, writes.size)
        assertTrue(writes.contains("meeting-a" to "first a"))
        assertTrue(writes.contains("meeting-b" to "first b"))
        assertNull(saver.pendingText("meeting-a"))
        assertNull(saver.pendingText("meeting-b"))
    }

    @Test
    fun `typing again in the same meeting coalesces to the latest text`() = runTest {
        val writes = mutableListOf<Pair<String, String>>()
        val saver = saver(write = { sessionId, text -> writes += sessionId to text })

        saver.save("meeting-a", "one")
        saver.save("meeting-a", "two")
        assertEquals("two", saver.pendingText("meeting-a"))

        advanceTimeBy(350)
        runCurrent()
        assertEquals(listOf("meeting-a" to "two"), writes)
        assertNull(saver.pendingText("meeting-a"))
    }

    @Test
    fun `pending text serves the latest draft while the debounce is deferred`() = runTest {
        val writes = mutableListOf<Pair<String, String>>()
        val saver = saver(write = { sessionId, text -> writes += sessionId to text })

        saver.save("meeting-a", "draft one")
        saver.save("meeting-a", "draft two")
        advanceTimeBy(349)
        runCurrent()

        assertEquals("draft two", saver.pendingText("meeting-a"))
        assertTrue(writes.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertNull(saver.pendingText("meeting-a"))
    }

    @Test
    fun `flush writes the latest input without waiting for the debounce`() = runTest {
        val writes = mutableListOf<Pair<String, String>>()
        val saver = saver(write = { sessionId, text -> writes += sessionId to text })

        saver.save("meeting-a", "latest draft")
        saver.flush("meeting-a")

        assertEquals(listOf("meeting-a" to "latest draft"), writes)
        assertNull(saver.pendingText("meeting-a"))
    }

    @Test
    fun `reader text is written byte for byte`() = runTest {
        val text = "  leading space\n\nline two\n"
        val writes = mutableListOf<String>()
        val saver = saver(write = { _, saved -> writes += saved })

        saver.save("meeting-a", text)
        assertEquals(text, saver.pendingText("meeting-a"))
        saver.flush("meeting-a")

        assertEquals(listOf(text), writes)
        assertNull(saver.pendingText("meeting-a"))
    }

    @Test
    fun `flushAll writes every meeting with pending text`() = runTest {
        val writes = mutableListOf<Pair<String, String>>()
        val saver = saver(write = { sessionId, text -> writes += sessionId to text })

        saver.save("meeting-a", "a notes")
        saver.save("meeting-b", "b notes")
        saver.flushAll()

        assertEquals(2, writes.size)
        assertTrue(writes.contains("meeting-a" to "a notes"))
        assertTrue(writes.contains("meeting-b" to "b notes"))
        assertNull(saver.pendingText("meeting-a"))
        assertNull(saver.pendingText("meeting-b"))
    }

    @Test
    fun `a failed write keeps the text pending and flush rethrows the writer failure`() = runTest {
        val failures = mutableListOf<Throwable>()
        val saver = saver(
            write = { _, _ -> throw IOException("disk full") },
            onFailure = { failures += it }
        )

        saver.save("meeting-a", "unsaved words")
        advanceTimeBy(350)
        runCurrent()
        assertEquals("unsaved words", saver.pendingText("meeting-a"))
        assertTrue(failures.any { it is IOException })

        val flushFailure = runCatching { saver.flush("meeting-a") }.exceptionOrNull()
        assertTrue(flushFailure is IOException)
        assertEquals("unsaved words", saver.pendingText("meeting-a"))
        assertTrue(failures.count { it is IOException } >= 2)
    }

    @Test
    fun `an old canceled write does not clear text a newer save made pending`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val saver = saver(write = { _, text ->
            if (text == "one") {
                started.complete(Unit)
                withContext(NonCancellable) { release.await() }
            }
            writes += text
        })

        saver.save("meeting-a", "one")
        advanceTimeBy(350)
        runCurrent()
        started.await()

        saver.save("meeting-a", "two")
        assertEquals("two", saver.pendingText("meeting-a"))
        release.complete(Unit)
        advanceTimeBy(350)
        runCurrent()

        assertEquals(listOf("one", "two"), writes)
        assertNull(saver.pendingText("meeting-a"))
    }

    @Test
    fun `flush loops when new text arrives while the writer is running`() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<String>()
        val saver = saver(write = { _, text ->
            if (text == "one") {
                firstStarted.complete(Unit)
                release.await()
            }
            writes += text
        })

        saver.save("meeting-a", "one")
        val flushing = async { saver.flush("meeting-a") }
        firstStarted.await()

        saver.save("meeting-a", "two")
        release.complete(Unit)
        flushing.await()

        assertEquals(listOf("one", "two"), writes)
        assertNull(saver.pendingText("meeting-a"))
    }
}
