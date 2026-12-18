package com.kiku.app.capture

import com.kiku.core.CaptureAppIdentity
import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureRequestScopeTest {

    @Test
    fun `existing callers keep the all eligible default`() {
        val request = CaptureRequest("session", CaptureTier.PLAYBACK)
        assertEquals(ResolvedCaptureScope.AllEligible, request.captureScope)
    }

    @Test
    fun `a prepared request carries the frozen selected scope`() {
        val scope = ResolvedCaptureScope.SelectedApps(listOf(CaptureAppIdentity("com.example.a", 10_001)))
        val request = CaptureRequest("session", CaptureTier.PLAYBACK, captureScope = scope)
        assertEquals(scope, request.captureScope)
    }
}
