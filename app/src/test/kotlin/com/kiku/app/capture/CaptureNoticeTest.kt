package com.kiku.app.capture

import com.kiku.core.CaptureTier
import com.kiku.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureNoticeTest {

    @Test
    fun `platform silencing is reported distinctly from digital silence`() {
        val notices = CaptureNotices.of(CaptureState(remoteSilent = true, remoteSilenced = true))
        assertEquals(1, notices.size)
        assertEquals(CaptureNoticeKind.REMOTE_PLATFORM_SILENCED, notices.single().kind)
        assertTrue(notices.single().message.contains("silenced"))
    }

    @Test
    fun `a stopped remote stream is a notice and a stop-and-restart interruption`() {
        val state = captureState(
            CapturePhase.RECORDING, CaptureTier.PLAYBACK, "s1", 0L, false, 0f, 0f,
            false, false, false, false, 0L, "projection-stopped", null, null
        )
        val interruption = state.interruption
        assertEquals(CaptureRecoveryAction.STOP_AND_RESTART, interruption?.action)
        assertEquals(true, interruption?.requiresFreshProjection)
        assertEquals(Stream.THEM, interruption?.stream)
        assertEquals(CaptureNoticeKind.REMOTE_STOPPED, CaptureNotices.of(state).single().kind)
    }

    @Test
    fun `a dead shell is interrupted without claiming a fresh projection`() {
        val interruption = CaptureInterruption.of("shizuku-died")
        assertEquals(false, interruption?.requiresFreshProjection)
        assertEquals(CaptureRecoveryAction.STOP_AND_RESTART, interruption?.action)
    }

    @Test
    fun `no interruption survives a clean state`() {
        assertNull(CaptureInterruption.of(null))
        assertNull(CaptureState().interruption)
        assertTrue(CaptureNotices.of(CaptureState()).isEmpty())
    }
}
