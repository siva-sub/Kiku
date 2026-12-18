package com.kiku.app.controller

import com.kiku.app.capture.CaptureInterruption
import com.kiku.app.capture.CaptureNoticeKind
import com.kiku.app.capture.CaptureRecoveryAction
import com.kiku.app.capture.CaptureState
import com.kiku.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSourceWarningsTest {

    @Test
    fun `a quiet capture has no source warnings`() {
        assertTrue(CaptureSourceWarnings.of(CaptureState()).isEmpty())
    }

    @Test
    fun `a stopped projection is an explicit stop-and-restart warning`() {
        val warning = CaptureSourceWarnings.of(
            CaptureState(
                remoteStoppedReason = "projection-stopped",
                interruption = CaptureInterruption.of("projection-stopped")
            )
        ).single()

        assertEquals(CaptureNoticeKind.REMOTE_STOPPED, warning.kind)
        assertEquals(Stream.THEM, warning.stream)
        assertEquals(CaptureRecoveryAction.STOP_AND_RESTART, warning.recovery)
        assertTrue(warning.requiresFreshProjection)
    }

    @Test
    fun `a dead binder is stopped without claiming a projection reattach`() {
        val warning = CaptureSourceWarnings.of(
            CaptureState(
                remoteStoppedReason = "shizuku-died",
                interruption = CaptureInterruption.of("shizuku-died")
            )
        ).single()

        assertEquals(CaptureRecoveryAction.STOP_AND_RESTART, warning.recovery)
        assertFalse(warning.requiresFreshProjection)
        assertEquals(
            listOf(CaptureRecoveryAction.NONE, CaptureRecoveryAction.STOP_AND_RESTART),
            CaptureRecoveryAction.entries
        )
    }

    @Test
    fun `microphone notices keep their own recovery-free warning`() {
        val warning = CaptureSourceWarnings.of(CaptureState(micSilent = true)).single()

        assertEquals(CaptureNoticeKind.MIC_SILENT, warning.kind)
        assertEquals(CaptureRecoveryAction.NONE, warning.recovery)
    }
}
