package com.kiku.app.capture

import com.kiku.core.CaptureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureScopeSettingsTest {

    private class MemoryStorage(var value: String? = null) : CaptureScopeStorage {
        override fun read(): String? = value
        override fun write(value: String) { this.value = value }
    }

    @Test
    fun `no stored choice means all eligible`() {
        assertEquals(CaptureScope.AllEligible, CaptureScopeSettings(MemoryStorage()).load())
    }

    @Test
    fun `selected package names persist without uids and de-duplicate`() {
        val storage = MemoryStorage()
        val settings = CaptureScopeSettings(storage)
        settings.select(listOf("com.example.b", "com.example.a", "com.example.b"))
        assertEquals("selected-apps:com.example.b,com.example.a", storage.value)
        assertEquals(listOf("com.example.b", "com.example.a"), settings.selectedPackages())
    }

    @Test
    fun `a corrupt stored value loads an empty selection rather than all eligible`() {
        val settings = CaptureScopeSettings(MemoryStorage("not-a-scope"))
        val loaded = settings.load()
        assertTrue("a corrupt preference widened to every app", loaded is CaptureScope.SelectedApps)
        assertEquals(emptyList<String>(), (loaded as CaptureScope.SelectedApps).packages)
    }

    @Test
    fun `saving all eligible replaces a selected choice`() {
        val storage = MemoryStorage("selected-apps:com.example.a")
        val settings = CaptureScopeSettings(storage)
        settings.selectAll()
        assertEquals(CaptureScope.AllEligible, settings.load())
        assertEquals(emptyList<String>(), settings.selectedPackages())
    }
}
