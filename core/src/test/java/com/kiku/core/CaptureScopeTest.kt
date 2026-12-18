package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureScopeTest {

    @Test
    fun `selected packages are trimmed de-duplicated and ordered`() {
        val scope = CaptureScope.SelectedApps.of(listOf(" com.example.b ", "com.example.a", "com.example.b", " "))
        assertEquals(listOf("com.example.b", "com.example.a"), scope.packages)
    }

    @Test
    fun `an empty selected scope is representable and does not become all eligible`() {
        val empty = CaptureScope.SelectedApps(emptyList())
        assertEquals(emptyList<String>(), empty.packages)
    }

    @Test
    fun `resolved apps expose distinct uids for shared uid packages`() {
        val resolved = ResolvedCaptureScope.SelectedApps(
            listOf(
                CaptureAppIdentity("com.example.one", 10_001),
                CaptureAppIdentity("com.example.two", 10_001),
                CaptureAppIdentity("com.example.three", 10_002)
            )
        )
        assertEquals(listOf(10_001, 10_002), resolved.uids)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a resolved selected scope cannot be empty`() {
        ResolvedCaptureScope.SelectedApps(emptyList())
    }

    @Test
    fun `the all eligible scope round trips`() {
        assertEquals(CaptureScope.AllEligible, CaptureScopeCodec.decode(CaptureScopeCodec.encode(CaptureScope.AllEligible)))
    }

    @Test
    fun `selected package names round trip without uids`() {
        val scope = CaptureScope.SelectedApps.of(listOf("com.example.a", "com.example.b"))
        val encoded = CaptureScopeCodec.encode(scope)
        assertEquals("selected-apps:com.example.a,com.example.b", encoded)
        assertEquals(scope, CaptureScopeCodec.decode(encoded))
    }

    @Test
    fun `a missing preference defaults to all eligible`() {
        assertEquals(CaptureScope.AllEligible, CaptureScopeCodec.decode(null))
    }

    @Test
    fun `a corrupt preference fails closed instead of widening to all eligible`() {
        assertEquals(CaptureScope.SelectedApps(emptyList()), CaptureScopeCodec.decode("{\"wat\":true}"))
        assertEquals(CaptureScope.SelectedApps(emptyList()), CaptureScopeCodec.decode("all-eligible:com.example"))
        assertEquals(CaptureScope.SelectedApps(emptyList()), CaptureScopeCodec.decode(""))
    }

    @Test
    fun `an empty selected preference stays empty`() {
        assertEquals(
            CaptureScope.SelectedApps(emptyList()),
            CaptureScopeCodec.decode("selected-apps:")
        )
    }
}
