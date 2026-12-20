package com.kiku.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * STOP, CANCEL, a failed commit and onDestroy all run on different threads. The gate is the one place that
 * decides which of them may close the session, so the single-winner rule is asserted without Android.
 */
class CaptureServiceStateTest {

    private val state = CaptureServiceState()

    @Test
    fun `mic loss while waiting for consent releases only its prepared slot`() {
        val token = started(state)
        assertFalse(state.claimFailedPrepare(token))
        state.finishPrepare()
        assertTrue(state.claimFailedPrepare(token))
        assertFalse(state.accepts(token))
        assertFalse(state.claimFailedPrepare(token))
        state.finishTeardown()
        val retry = started(state)
        state.finishPrepare()
        assertFalse(state.claimFailedPrepare(token))
        assertTrue(state.accepts(retry))
    }

    private fun started(state: CaptureServiceState): Long {
        val claim = state.beginPrepare()
        assertTrue("prepare was rejected: $claim", claim is CaptureServiceState.PrepareClaim.Started)
        return (claim as CaptureServiceState.PrepareClaim.Started).token
    }

    @Test
    fun `two concurrent teardown claims have exactly one winner`() {
        started(state)
        state.finishPrepare()
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val winners = AtomicInteger()
        val done = CountDownLatch(2)
        repeat(2) { index ->
            Thread(
                {
                    ready.countDown()
                    go.await(2, TimeUnit.SECONDS)
                    if (state.beginTeardown()) winners.incrementAndGet()
                    done.countDown()
                },
                "capture-teardown-$index"
            ).start()
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        go.countDown()
        assertTrue("teardown claims did not finish", done.await(2, TimeUnit.SECONDS))
        assertEquals(1, winners.get())
    }

    @Test
    fun `a second prepare is refused until the old session has finished tearing down`() {
        val token = started(state)
        state.finishPrepare()
        assertTrue(state.accepts(token))
        assertTrue(state.beginTeardown())
        assertFalse(state.accepts(token))
        assertTrue(state.isTearingDown())

        val rejected = state.beginPrepare()
        assertTrue(rejected is CaptureServiceState.PrepareClaim.Rejected)
        assertEquals(CaptureErrorCode.SERVICE_UNAVAILABLE, (rejected as CaptureServiceState.PrepareClaim.Rejected).code)

        state.finishTeardown()
        assertFalse(state.isTearingDown())
        val next = started(state)
        assertFalse("the old session's callback was accepted", state.accepts(token))
        assertTrue("the new session's callback was rejected", state.accepts(next))
    }

    @Test
    fun `a prepare that fails releases the gate and rejects its callbacks`() {
        val failed = started(state)
        state.abandonPrepare()
        assertFalse(state.accepts(failed))

        val next = started(state)
        assertTrue(state.accepts(next))
    }

    @Test
    fun `teardown is refused while a prepare is still opening the microphone`() {
        val token = started(state)
        assertFalse("teardown claimed a session that was still opening", state.beginTeardown())
        assertTrue(state.accepts(token))

        state.finishPrepare()
        assertTrue(state.beginTeardown())
    }

    @Test
    fun `teardown with no prepared session still owns the terminal transition`() {
        assertTrue(state.beginTeardown())
        assertFalse(state.beginTeardown())
        state.finishTeardown()
        started(state)
        state.finishPrepare()
        assertTrue(state.beginTeardown())
    }
}
