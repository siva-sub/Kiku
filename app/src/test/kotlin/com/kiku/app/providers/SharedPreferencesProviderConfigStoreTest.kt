package com.kiku.app.providers

import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderProfileConfig
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Profiles for local and cloud are independent, and the old two-key layout is only a migration input. */
class SharedPreferencesProviderConfigStoreTest {

    private val preferences = FakeProviderPreferences()
    private val store = SharedPreferencesProviderConfigStore(preferences)

    @Test
    fun `local and cloud profiles coexist and survive a switch`() {
        store.putProfile(
            Role.NOTES, ProviderClass.NETWORK,
            ProviderProfileConfig("https://api.example.test/v1", "cloud", false)
        )
        store.putProfile(
            Role.NOTES, ProviderClass.LOCAL_SERVER,
            ProviderProfileConfig("http://192.168.1.10:8080/v1", "lan", true)
        )
        store.putSelectedClass(Role.NOTES, ProviderClass.NETWORK)

        assertEquals("cloud", store.model(Role.NOTES))
        assertEquals("https://api.example.test/v1", store.endpoint(Role.NOTES))
        store.putSelectedClass(Role.NOTES, ProviderClass.LOCAL_SERVER)
        assertEquals("lan", store.model(Role.NOTES))
        assertTrue(store.profile(Role.NOTES, ProviderClass.LOCAL_SERVER)?.allowInsecureLocal == true)
        assertEquals("cloud", store.profile(Role.NOTES, ProviderClass.NETWORK)?.model)
    }

    @Test
    fun `a cleartext opt-in is persisted and defaults off`() {
        store.putProfile(Role.CHAT, ProviderClass.LOCAL_SERVER, ProviderProfileConfig("https://nas.local/v1", "m"))
        assertFalse(store.profile(Role.CHAT, ProviderClass.LOCAL_SERVER)?.allowInsecureLocal == true)

        store.putProfile(
            Role.CHAT, ProviderClass.LOCAL_SERVER,
            ProviderProfileConfig("http://192.168.1.10/v1", "m", true)
        )
        assertTrue(store.profile(Role.CHAT, ProviderClass.LOCAL_SERVER)?.allowInsecureLocal == true)
    }

    @Test
    fun `the legacy role-wide keys are readable but are not an active profile`() {
        preferences.put(mapOf("notes.endpoint" to "https://old.example.test/v1", "notes.model" to "old"))
        store.putSelectedClass(Role.NOTES, ProviderClass.NETWORK)

        assertNull(store.profile(Role.NOTES, ProviderClass.NETWORK))
        assertEquals("https://old.example.test/v1", store.legacyProfile(Role.NOTES)?.endpoint)
        assertEquals("old", store.legacyProfile(Role.NOTES)?.model)
        assertFalse(store.legacyProfile(Role.NOTES)?.allowInsecureLocal == true)

        store.clearLegacy(Role.NOTES)
        assertNull(store.legacyProfile(Role.NOTES))
    }

    @Test
    fun `the selected class is durable and defaults to absent`() {
        assertNull(store.selectedClass(Role.NOTES))
        store.putSelectedClass(Role.NOTES, ProviderClass.LOCAL_SERVER)
        assertEquals(ProviderClass.LOCAL_SERVER, store.selectedClass(Role.NOTES))
    }

    private class FakeProviderPreferences : ProviderPreferences {
        private val values = mutableMapOf<String, String>()
        override fun string(key: String): String? = values[key]
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun put(values: Map<String, String>) { this.values.putAll(values) }
        override fun remove(keys: Set<String>) { keys.forEach(values::remove) }
    }
}
