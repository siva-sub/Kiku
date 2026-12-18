package com.kiku.app.capture

import com.kiku.core.CaptureTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureSourceProfileTest {

    @Test
    fun `microphone only has no remote source`() {
        val profile = CaptureProfiles.of(CaptureTier.MIC_ONLY)
        assertNull(profile.them)
        assertFalse(profile.appScopeApplies)
        assertFalse(profile.capturesBothSidesOfCalls)
    }

    @Test
    fun `playback is app audio and never a call`() {
        val profile = CaptureProfiles.of(CaptureTier.PLAYBACK)
        assertEquals(CaptureSourceKind.APP_PLAYBACK, profile.them?.kind)
        assertTrue(profile.appScopeApplies)
        assertFalse(profile.capturesVoipCallAudio)
        assertFalse(profile.capturesTelephonyDownlink)
        assertFalse(profile.capturesTelephonyUplink)
        assertFalse(profile.capturesBothSidesOfCalls)
    }

    @Test
    fun `privileged is microphone plus telephony downlink and not voip or both sides`() {
        val profile = CaptureProfiles.of(CaptureTier.PRIVILEGED)
        assertEquals(CaptureSourceKind.TELEPHONY_DOWNLINK, profile.them?.kind)
        assertFalse(profile.appScopeApplies)
        assertTrue(profile.capturesTelephonyDownlink)
        assertFalse(profile.capturesTelephonyUplink)
        assertFalse(profile.capturesVoipCallAudio)
        assertFalse(profile.capturesBothSidesOfCalls)
        assertTrue(profile.caveats.any { it.contains("VoIP") })
    }

    @Test
    fun `no shipped tier claims voip or both sides`() {
        CaptureTier.entries.forEach { tier ->
            val profile = tier.captureProfile()
            assertFalse("$tier claimed VoIP", profile.capturesVoipCallAudio)
            assertFalse("$tier claimed both sides", profile.capturesBothSidesOfCalls)
        }
    }
}
