package com.kiku.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session clock is the common timebase both tapes are indexed by (ADR-0002). Its whole job is that a
 * paused minute is not a minute of the meeting, so the arithmetic is asserted rather than trusted.
 */
class SessionTimebaseTest {

    private var nowNanos = 1_000_000_000L
    private val clock = SessionTimebase { nowNanos }

    @Test
    fun `elapsed starts at zero and follows the monotonic clock`() {
        clock.start()
        assertEquals(0L, clock.elapsedMs())
        nowNanos += 1_500_000_000L
        assertEquals(1_500L, clock.elapsedMs())
        assertEquals(24_000L, clock.samples())
    }

    @Test
    fun `paused time is excluded from elapsed and from the sample index`() {
        clock.start()
        nowNanos += 2_000_000_000L
        clock.pause()
        nowNanos += 60_000_000_000L
        assertEquals(2_000L, clock.elapsedMs())
        clock.resume()
        nowNanos += 1_000_000_000L
        assertEquals(3_000L, clock.elapsedMs())
        assertEquals(48_000L, clock.samples())
    }

    @Test
    fun `pausing twice does not double count and resuming while running is a no-op`() {
        clock.start()
        nowNanos += 1_000_000_000L
        clock.pause()
        nowNanos += 5_000_000_000L
        clock.pause()
        assertEquals(1_000L, clock.elapsedMs())
        clock.resume()
        clock.resume()
        nowNanos += 1_000_000_000L
        assertEquals(2_000L, clock.elapsedMs())
    }

    @Test
    fun `before start the clock reports nothing, and stop freezes the elapsed time`() {
        assertEquals(0L, clock.elapsedMs())
        assertEquals(0L, clock.samples())
        assertFalse(clock.isStarted)
        clock.start()
        nowNanos += 2_000_000_000L
        clock.stop()
        assertTrue(clock.isStarted)
        assertFalse(clock.isRunning)
        nowNanos += 10_000_000_000L
        assertEquals(2_000L, clock.elapsedMs())
    }
}
