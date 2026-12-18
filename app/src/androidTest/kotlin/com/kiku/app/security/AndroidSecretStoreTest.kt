package com.kiku.app.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderProfileKey
import com.kiku.pipeline.gateway.Role
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real Keystore checks use an isolated fixture directory, never the reader's provider-key files. */
@RunWith(AndroidJUnit4::class)
class AndroidSecretStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kiku.test.keys.${UUID.randomUUID()}"
    private val root = File(context.cacheDir, "test-provider-keys-${UUID.randomUUID()}")
    private val store = AndroidSecretStore(root, KeystoreAead(alias))
    private val syntheticKey = "fixture-" + UUID.randomUUID()
    private val profile = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://fixture.invalid/v1")

    @After
    fun cleanUp() {
        root.deleteRecursively()
        KeystoreAead(alias).deleteKey()
    }

    @Test
    fun storesReadsAndRemovesAKey() {
        store.put(profile, syntheticKey)
        assertTrue(store.has(profile))
        assertTrue(store.get(profile) == syntheticKey)
        store.remove(profile)
        assertFalse(store.has(profile))
    }

    @Test
    fun theFileDoesNotContainTheKey() {
        store.put(profile, syntheticKey)
        val files = root.listFiles().orEmpty().filter { it.isFile }
        assertTrue("expected an encrypted fixture file", files.isNotEmpty())
        files.forEach { file ->
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(syntheticKey))
        }
    }

    @Test
    fun aTamperedKeyIsReportedAbsent() {
        store.put(profile, syntheticKey)
        val file = root.listFiles().orEmpty().single { it.isFile }
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 0x01).toByte()
        file.writeBytes(bytes)
        assertFalse(store.has(profile))
        try {
            store.get(profile)
            throw AssertionError("expected an integrity failure")
        } catch (expected: SecretIntegrityException) {
            assertTrue(expected.message.orEmpty().contains("provider-key"))
        }
    }

    @Test
    fun anotherEndpointCannotReadTheKey() {
        store.put(profile, syntheticKey)
        val other = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://other.invalid/v1")
        assertFalse(store.has(other))
        assertTrue(store.get(other) == null)
    }
}
