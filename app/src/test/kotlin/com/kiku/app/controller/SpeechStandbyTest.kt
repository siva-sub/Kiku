package com.kiku.app.controller

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SpeechStandbyTest {
    private class Decoder : AutoCloseable {
        val closed = CompletableDeferred<Unit>()
        var count = 0
        override fun close() { count++; closed.complete(Unit) }
    }

    @Test fun `share one load, claim exactly once and do not close the live owner`() = runBlocking {
        val ready = SpeechStandby<Decoder>(this, 1000)
        val one = Decoder()
        ready.begin("pack") { one }
        ready.begin("pack") { error("duplicate warmup") }
        assertSame(one, ready.claim("pack"))
        assertNull(ready.claim("pack"))
        assertEquals(0, one.count)
        one.close()
    }

    @Test fun `stale load never crosses a changed pack or leaks a native handle`() = runBlocking {
        val ready = SpeechStandby<Decoder>(this, 1000)
        val first = Decoder()
        ready.begin("old") { first }
        assertNull(ready.claim("new"))
        withTimeout(500) { first.closed.await() }
        assertEquals(1, first.count)
    }

    @Test fun `expiry frees a model even if nobody records`() = runBlocking {
        val ready = SpeechStandby<Decoder>(this, 30)
        val one = Decoder()
        ready.begin("pack") { one }
        withTimeout(2000) { one.closed.await() }
        assertNull(ready.claim("pack"))
        assertEquals(1, one.count)
    }

    @Test fun `a cancelled recording cannot orphan an in flight warmup`() = runBlocking {
        val ready = SpeechStandby<Decoder>(this, 500)
        val gate = CompletableDeferred<Unit>()
        val one = Decoder()
        ready.begin("pack") { gate.await(); one }
        val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { ready.claim("pack") }
        pending.cancel()
        gate.complete(Unit)
        withTimeout(1500) { one.closed.await() }
        assertEquals(1, one.count)
    }

    @Test fun `unavailable prewarm falls back to the normal loader`() = runBlocking {
        val ready = SpeechStandby<Decoder>(this, 300)
        ready.begin("pack") { null }
        assertNull(ready.claim("pack"))
    }
}
