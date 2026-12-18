package com.kiku.app.capture

import com.kiku.core.CaptureAppIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackScopeGuardTest {

    private val selected = listOf(
        CaptureAppIdentity("com.example.a", 10_001),
        CaptureAppIdentity("com.example.b", 10_002)
    )

    @Test
    fun `a same-uid package update is allowed`() {
        val guard = SelectedUidScopeGuard(selected)

        assertNull(guard.onPackageEvent("com.example.a", 10_001))
        assertNull(guard.onPackageEvent("com.example.b", 10_002))
    }

    @Test
    fun `an unrelated package event never widens or stops the capture`() {
        val guard = SelectedUidScopeGuard(selected)

        assertNull(guard.onPackageEvent("com.example.other", 10_099))
        assertNull(guard.onPackageEvent("com.example.other", null))
    }

    @Test
    fun `a changed uid stops the remote stream with a content-free reason`() {
        val guard = SelectedUidScopeGuard(selected)

        val reason = guard.onPackageEvent("com.example.a", 10_099)

        assertEquals(SelectedUidScopeGuard.REASON_UID_CHANGED, reason)
        assertFalse(reason.orEmpty().contains("com.example"))
    }

    @Test
    fun `a removed selected package stops the remote stream and only reports once`() {
        val guard = SelectedUidScopeGuard(selected)

        assertEquals(SelectedUidScopeGuard.REASON_PACKAGE_REMOVED, guard.onPackageEvent("com.example.a", null))
        assertNull(guard.onPackageEvent("com.example.b", null))
        assertNull(guard.onPackageEvent("com.example.a", null))
    }
}
