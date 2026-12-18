package com.kiku.app.capture

import com.kiku.core.CaptureTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Commit must refuse a remote tier whose platform prerequisite is missing, and never downgrade it silently. */
class CaptureCommitCheckTest {

    @Test
    fun `the microphone tier needs no remote prerequisite`() {
        assertNull(CaptureCommitCheck.problem(CaptureTier.MIC_ONLY, hasFreshGrant = false))
    }

    @Test
    fun `the playback tier needs a fresh projection grant`() {
        val problem = CaptureCommitCheck.problem(CaptureTier.PLAYBACK, hasFreshGrant = false)
        assertEquals(CaptureErrorCode.PROJECTION_REQUIRED, problem?.code)
        assertNull(CaptureCommitCheck.problem(CaptureTier.PLAYBACK, hasFreshGrant = true))
    }
}
