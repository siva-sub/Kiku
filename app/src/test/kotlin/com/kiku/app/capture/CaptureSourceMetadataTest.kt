package com.kiku.app.capture

import com.kiku.core.CaptureAppIdentity
import com.kiku.core.CaptureTier
import com.kiku.core.ResolvedCaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSourceMetadataTest {

    @Test
    fun `selected playback metadata names packages without uids`() {
        val scope = ResolvedCaptureScope.SelectedApps(
            listOf(CaptureAppIdentity("com.example.a", 10_001), CaptureAppIdentity("com.example.b", 10_002))
        )
        val metadata = captureSourceMetadata(CaptureTier.PLAYBACK, scope)
        assertFalse(metadata.allEligible)
        assertEquals(listOf("com.example.a", "com.example.b"), metadata.selectedPackages)
        assertEquals(CaptureSourceKind.APP_PLAYBACK, metadata.profile.them?.kind)
    }

    @Test
    fun `all eligible metadata carries no package names`() {
        val metadata = captureSourceMetadata(CaptureTier.PLAYBACK, ResolvedCaptureScope.AllEligible)
        assertTrue(metadata.allEligible)
        assertEquals(emptyList<String>(), metadata.selectedPackages)
    }

    @Test
    fun `a request exposes the same metadata as its frozen scope`() {
        val scope = ResolvedCaptureScope.SelectedApps(listOf(CaptureAppIdentity("com.example.a", 10_001)))
        val request = CaptureRequest("session", CaptureTier.PLAYBACK, captureScope = scope)
        assertEquals(scope, request.captureScope)
        assertEquals(listOf("com.example.a"), request.sourceMetadata().selectedPackages)
    }
}
