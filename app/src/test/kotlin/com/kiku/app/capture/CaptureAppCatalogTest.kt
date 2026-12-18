package com.kiku.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureAppCatalogTest {

    private val apps = listOf(
        CaptureApp("com.example.one", "One", 10_001),
        CaptureApp("com.example.two", "Two", 10_001),
        CaptureApp("com.example.three", "Three", 10_002),
        CaptureApp("com.example.one", "One duplicate", 10_001),
        CaptureApp("com.kiku.app", "Kiku", 10_003)
    )

    @Test
    fun `the catalog hides Kiku and de-duplicates packages`() {
        val normalized = CaptureAppCatalog.normalize(apps, ownPackage = "com.kiku.app")
        assertEquals(listOf("com.example.one", "com.example.three", "com.example.two"), normalized.map { it.packageName })
    }

    @Test
    fun `shared uid peers name every package a uid filter also captures`() {
        val normalized = CaptureAppCatalog.normalize(apps, ownPackage = "com.kiku.app")
        val one = normalized.first { it.packageName == "com.example.one" }
        assertEquals(listOf("com.example.two"), CaptureAppCatalog.sharedUidPeers(normalized, one).map { it.packageName })
    }
}
