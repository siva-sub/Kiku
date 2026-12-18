package com.kiku.app.platform.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuStatusEvaluatorTest {

    private fun facts(
        sdkInt: Int = 34,
        binderAlive: Boolean = true,
        managerInstalled: Boolean? = true,
        version: Int = 13,
        selfPermissionGranted: Boolean = true,
        captureAudioPermissionGranted: Boolean = true,
        serverUid: Int = 2000,
        serverIsShell: Boolean = true,
        failure: String? = null
    ) = ShizukuFacts(
        sdkInt, binderAlive, managerInstalled, version, selfPermissionGranted,
        captureAudioPermissionGranted, serverUid, serverIsShell, failure
    )

    @Test
    fun `android 13 is unsupported`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(sdkInt = 33))
        assertEquals(ShizukuUnavailableReason.UNSUPPORTED_ANDROID, (status as ShizukuStatus.Unavailable).detail)
    }

    @Test
    fun `a missing manager asks for an install`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(binderAlive = false, managerInstalled = false))
        assertEquals(ShizukuUnavailableReason.MANAGER_MISSING, (status as ShizukuStatus.Unavailable).detail)
        assertEquals(ShizukuSetupAction.INSTALL_MANAGER, status.action)
    }

    @Test
    fun `an unverifiable manager state is not reported as missing`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(binderAlive = false, managerInstalled = null))
        assertEquals(ShizukuUnavailableReason.SERVER_NOT_RUNNING, (status as ShizukuStatus.Unavailable).detail)
        assertEquals(ShizukuSetupAction.OPEN_MANAGER, status.action)
    }

    @Test
    fun `a stopped server asks the reader to open the manager`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(binderAlive = false, managerInstalled = true))
        assertEquals(ShizukuUnavailableReason.SERVER_NOT_RUNNING, (status as ShizukuStatus.Unavailable).detail)
        assertEquals(ShizukuSetupAction.OPEN_MANAGER, status.action)
    }

    @Test
    fun `an old server asks for an update`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(version = 10))
        assertEquals(ShizukuUnavailableReason.SERVER_TOO_OLD, (status as ShizukuStatus.Unavailable).detail)
        assertEquals(ShizukuSetupAction.UPDATE_MANAGER, status.action)
    }

    @Test
    fun `a missing app grant is requestable`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(selfPermissionGranted = false))
        assertTrue(status is ShizukuStatus.PermissionRequired)
        assertTrue((status as ShizukuStatus.PermissionRequired).requestable)
    }

    @Test
    fun `a shell without CAPTURE_AUDIO_OUTPUT is a setup failure`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(captureAudioPermissionGranted = false))
        assertEquals(
            ShizukuUnavailableReason.SERVER_PERMISSION_MISSING,
            (status as ShizukuStatus.Unavailable).detail
        )
        assertEquals(ShizukuSetupAction.FIX_SERVER_PERMISSION, status.action)
    }

    @Test
    fun `a legacy root server is accepted when the gateway marks its uid supported`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(serverUid = 0, serverIsShell = true))
        assertTrue(status is ShizukuStatus.Ready)
    }

    @Test
    fun `a non-shell server is never called ready`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(serverUid = 10_234, serverIsShell = false))
        assertEquals(ShizukuUnavailableReason.SERVER_NOT_SHELL, (status as ShizukuStatus.Unavailable).detail)
    }

    @Test
    fun `a failed check names itself`() {
        val status = ShizukuStatusEvaluator.evaluate(facts(failure = "binder exploded"))
        assertEquals(ShizukuUnavailableReason.CHECK_FAILED, (status as ShizukuStatus.Unavailable).detail)
    }

    @Test
    fun `ready reports telephony downlink only`() {
        val status = ShizukuStatusEvaluator.evaluate(facts()) as ShizukuStatus.Ready
        assertTrue(status.capturesTelephonyDownlink)
        assertTrue(status.capturesDownlink)
        assertFalse(status.capturesVoipPlayback)
        assertFalse(status.capturesUplink)
        assertFalse(status.capturesBothSidesOfCalls)
    }
}
