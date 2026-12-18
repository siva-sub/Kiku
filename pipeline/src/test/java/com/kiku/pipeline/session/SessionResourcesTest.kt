package com.kiku.pipeline.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable

/**
 * The "no strays" contract (ADR-0024): everything adopted is released, in reverse order, exactly once, and a
 * close that throws does not stop the rest.
 */
class SessionResourcesTest {

    @Test
    fun `releases in reverse acquisition order`() {
        val released = mutableListOf<String>()
        val ledger = SessionResources()
        ledger.adopt("capture-mic") { released += "capture-mic" }
        ledger.adopt("service-foreground") { released += "service-foreground" }
        ledger.adopt("session-file") { released += "session-file" }

        val failures = ledger.releaseAll("test")

        assertTrue(failures.isEmpty())
        // Producers stop first, the session file closes last, because the others write to it.
        assertEquals(listOf("capture-mic", "service-foreground", "session-file"), released)
    }

    @Test
    fun `second release is a no-op`() {
        var closes = 0
        val ledger = SessionResources()
        ledger.adopt("lease-final-asr") { closes++ }

        ledger.releaseAll("first")
        val second = ledger.releaseAll("second")

        assertEquals(1, closes)
        assertTrue(second.isEmpty())
        assertFalse(ledger.holds("lease-final-asr"))
    }

    @Test
    fun `a throwing close does not stop the others`() {
        val released = mutableListOf<String>()
        val ledger = SessionResources()
        ledger.adopt("capture-mic") { released += "capture-mic" }
        ledger.adopt("worker-inference") { error("native handle already gone") }
        ledger.adopt("session-file") { released += "session-file" }

        val failures = ledger.releaseAll("crash")

        assertEquals(listOf("capture-mic", "session-file"), released)
        assertEquals(2, failures.size) // one real failure plus the summary line
        assertTrue(failures.any { it.startsWith("worker-inference:") })
    }

    @Test
    fun `adopting the same name twice is rejected`() {
        val ledger = SessionResources()
        ledger.adopt("lease-live-asr") { }
        assertThrows(IllegalStateException::class.java) { ledger.adopt("lease-live-asr") { } }
    }

    @Test
    fun `adopting after release is rejected`() {
        val ledger = SessionResources()
        ledger.releaseAll("done")
        assertThrows(IllegalStateException::class.java) { ledger.adopt("capture-mic") { } }
    }

    @Test
    fun `closeable overload is tracked by name`() {
        val closed = mutableListOf<String>()
        val resource = Closeable { closed += "model" }
        val ledger = SessionResources()
        ledger.track("lease-notes", resource)

        assertTrue(ledger.holds("lease-notes"))
        ledger.releaseAll("end")
        assertEquals(listOf("model"), closed)
    }
}
