package com.kiku.app.controller

import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TextRuntimeCacheTest {

    @Test fun `retirement for cleanup drains even a query that is still opening`() = runTest {
        val cache = TextRuntimeCache()
        val generator = FakeGenerator()
        val release = CompletableDeferred<Unit>()
        val opening = async { cache.query("s", "k", true) { release.await(); OpenedTextRuntime(generator) } }
        yield()
        val drain = async { cache.retireAll() }
        yield()
        assertFalse(drain.isCompleted)
        release.complete(Unit)
        opening.await()
        drain.await()
        assertTrue(generator.closed)
        assertNull(cache.cached("s", "k"))
    }

    private class FakeGenerator : TextGenerator {
        override val providerId: String = "fake-qwen"
        var closed = false
        var calls = 0
        val release = CompletableDeferred<Unit>()

        override suspend fun generate(request: GenerationRequest): GeneratedText {
            calls++
            release.await()
            return GeneratedText("answer", providerId, 1, 1, complete = true)
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `the gate answer and next utterance reuse one generator for the session`() = runTest {
        val cache = TextRuntimeCache()
        var opens = 0
        val first = cache.query("meeting", "key", local = true) {
            opens++
            OpenedTextRuntime(FakeGenerator())
        }
        val second = cache.query("meeting", "key", local = true) {
            opens++
            OpenedTextRuntime(FakeGenerator())
        }
        assertSame(first, second)
        assertEquals(1, opens)
    }

    @Test
    fun `a changed key retires the old generator and opens the new one`() = runTest {
        val cache = TextRuntimeCache()
        val old = FakeGenerator()
        cache.query("meeting", "old-key", local = true) { OpenedTextRuntime(old) }
        val fresh = FakeGenerator()
        cache.query("meeting", "new-key", local = true) { OpenedTextRuntime(fresh) }
        assertTrue(old.closed)
        assertFalse(fresh.closed)
    }

    @Test
    fun `a superseded question does not close the generator a newer session is using`() = runTest {
        val cache = TextRuntimeCache()
        val older = FakeGenerator()
        cache.query("meeting-a", "key-a", local = true) { OpenedTextRuntime(older) }
        val newer = FakeGenerator()
        cache.query("meeting-b", "key-b", local = true) { OpenedTextRuntime(newer) }
        cache.closeQuery("meeting-a")
        assertFalse(newer.closed)
        cache.closeQuery("meeting-b")
        assertTrue(newer.closed)
    }

    @Test
    fun `a retired generator closes only after its in-flight native call returns`() = runTest {
        val cache = TextRuntimeCache()
        val generator = FakeGenerator()
        val resident = cache.query("meeting", "key", local = true) { OpenedTextRuntime(generator) }
        val call = async { resident.generate(GenerationRequest("system", "prompt")) }
        yield()
        assertTrue(generator.calls == 1)
        cache.closeQuery("meeting")
        assertFalse(generator.closed)
        generator.release.complete(Unit)
        call.await()
        cache.drain()
        assertTrue(generator.closed)
    }

    @Test
    fun `notes cannot take the model from a running question`() = runTest {
        val cache = TextRuntimeCache()
        val generator = FakeGenerator()
        val resident = cache.query("meeting", "key", local = true) { OpenedTextRuntime(generator) }
        val call = async { resident.generate(GenerationRequest("system", "prompt")) }
        yield()
        assertEquals(
            "The text model is answering a question; try again when it finishes",
            cache.busyReason(TextOwner.NOTES)
        )
        assertEquals(
            "The text model is answering a question; try again when it finishes",
            cache.beginNotes()
        )
        generator.release.complete(Unit)
        call.await()
        cache.closeQuery("meeting")
        cache.drain()
        assertNull(cache.beginNotes())
        cache.endNotes()
    }
}
