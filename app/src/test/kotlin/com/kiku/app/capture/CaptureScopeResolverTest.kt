package com.kiku.app.capture

import com.kiku.core.CaptureScope
import com.kiku.core.ResolvedCaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureScopeResolverTest {

    private class FakeLookup(initial: Map<String, Int>) : AppUidLookup {
        val uids = initial.toMutableMap()
        override fun uidOf(packageName: String): Int? = uids[packageName]
    }

    @Test
    fun `all eligible needs no package lookup`() {
        val lookup = FakeLookup(emptyMap())
        val resolved = CaptureScopeResolver.resolve(CaptureScope.AllEligible, lookup)
        assertEquals(ResolvedCaptureScope.AllEligible, (resolved as ScopeResolution.Resolved).scope)
        assertNull(CaptureScopeResolver.verify(ResolvedCaptureScope.AllEligible, lookup))
    }

    @Test
    fun `selected packages freeze their current uids`() {
        val lookup = FakeLookup(mapOf("com.example.a" to 10_001, "com.example.b" to 10_002))
        val resolved = CaptureScopeResolver.resolve(
            CaptureScope.SelectedApps.of(listOf("com.example.a", "com.example.b")),
            lookup
        )
        val scope = (resolved as ScopeResolution.Resolved).scope as ResolvedCaptureScope.SelectedApps
        assertEquals(listOf(10_001, 10_002), scope.uids)
        assertEquals("com.example.a", scope.apps.first().packageName)
        assertNull(CaptureScopeResolver.verify(scope, lookup))
    }

    @Test
    fun `an empty selection is rejected and never widened to all eligible`() {
        val rejected = CaptureScopeResolver.resolve(CaptureScope.SelectedApps(emptyList()), FakeLookup(emptyMap()))
        assertTrue(rejected is ScopeResolution.Rejected)
        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_EMPTY, (rejected as ScopeResolution.Rejected).error.code)
    }

    @Test
    fun `an unavailable selected app is rejected instead of dropped`() {
        val lookup = FakeLookup(mapOf("com.example.a" to 10_001))
        val rejected = CaptureScopeResolver.resolve(
            CaptureScope.SelectedApps.of(listOf("com.example.a", "com.example.gone")),
            lookup
        )
        assertTrue(rejected is ScopeResolution.Rejected)
        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_UNAVAILABLE, (rejected as ScopeResolution.Rejected).error.code)
    }

    @Test
    fun `a reinstalled package with a new uid fails identity verification`() {
        val lookup = FakeLookup(mapOf("com.example.a" to 10_001))
        val frozen = ResolvedCaptureScope.SelectedApps(listOf(com.kiku.core.CaptureAppIdentity("com.example.a", 10_001)))
        lookup.uids["com.example.a"] = 10_099
        val error = CaptureScopeResolver.verify(frozen, lookup)
        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_CHANGED, error?.code)
    }

    @Test
    fun `an uninstalled package fails identity verification`() {
        val lookup = FakeLookup(emptyMap())
        val frozen = ResolvedCaptureScope.SelectedApps(listOf(com.kiku.core.CaptureAppIdentity("com.example.a", 10_001)))
        val error = CaptureScopeResolver.verify(frozen, lookup)
        assertEquals(CaptureErrorCode.CAPTURE_SCOPE_UNAVAILABLE, error?.code)
    }

    @Test
    fun `packages sharing a uid are captured as one uid rule`() {
        val lookup = FakeLookup(mapOf("com.example.one" to 10_001, "com.example.two" to 10_001))
        val resolved = CaptureScopeResolver.resolve(
            CaptureScope.SelectedApps.of(listOf("com.example.one", "com.example.two")),
            lookup
        )
        val scope = (resolved as ScopeResolution.Resolved).scope as ResolvedCaptureScope.SelectedApps
        assertEquals(2, scope.apps.size)
        assertEquals(listOf(10_001), scope.uids)
    }
}
