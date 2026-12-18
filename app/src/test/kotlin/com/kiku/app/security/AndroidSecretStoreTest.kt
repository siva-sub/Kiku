package com.kiku.app.security

import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.ProviderProfileKey
import com.kiku.pipeline.gateway.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Keys are opaque, endpoint-bound, and readable only under the exact profile that wrote them. */
class AndroidSecretStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): AndroidSecretStore =
        AndroidSecretStore(folder.newFolder("provider-keys"), XorAead())

    @Test
    fun `a key is readable only for its exact endpoint profile`() {
        val store = store()
        val hostA = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://a.example.test/v1")
        val hostB = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://b.example.test/v1")

        store.put(hostA, "sk-a")

        assertEquals("sk-a", store.get(hostA))
        assertTrue(store.has(hostA))
        assertNull(store.get(hostB))
        assertFalse(store.has(hostB))
        assertFalse(File(folder.root, "a.example.test").exists())
    }

    @Test
    fun `scheme and port changes are different profiles`() {
        val https = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://host.example.test:8443/v1")
        val http = ProviderProfileKey(Role.NOTES, ProviderClass.LOCAL_SERVER, "http://host.example.test:8443/v1")
        val otherPort = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://host.example.test:9443/v1")
        val store = store()
        store.put(https, "sk-https")

        assertNull(store.get(http))
        assertNull(store.get(otherPort))
    }

    @Test
    fun `a moved encrypted blob fails its profile binding`() {
        val store = store()
        val hostA = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://a.example.test/v1")
        val hostB = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://b.example.test/v1")
        store.put(hostA, "sk-a")

        val root = folder.root
        val source = root.walkTopDown().first { it.name == "${hostA.secretName}.bin" }
        source.copyTo(File(source.parentFile, "${hostB.secretName}.bin"))

        assertFalse(store.has(hostB))
    }

    @Test
    fun `the legacy role key is readable only through the migration surface`() {
        val root = folder.newFolder("legacy-keys")
        val store = AndroidSecretStore(root, XorAead())
        val legacy = File(root, "notes.bin")
        // The store's own EncryptedFileStore uses the same AAD scheme; write through a temporary store.
        val legacyStore = EncryptedFileStore(root, XorAead(), "provider-key")
        legacyStore.write("notes", "sk-legacy".toByteArray())
        assertTrue(legacy.exists())

        assertEquals("sk-legacy", store.legacy(Role.NOTES))
        store.removeLegacy(Role.NOTES)
        assertFalse(legacy.exists())
        assertNull(store.legacy(Role.NOTES))
    }

    /** Deterministic authenticated stand-in; the Android Keystore is exercised in androidTest. */
    private class XorAead : Aead {
        override fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray =
            byteArrayOf(7) + plaintext.map { (it.toInt() xor 0x5A).toByte() } + aad

        override fun open(ciphertext: ByteArray, aad: ByteArray): ByteArray {
            require(ciphertext.isNotEmpty() && ciphertext[0] == 7.toByte()) { "bad header" }
            require(ciphertext.takeLast(aad.size).toByteArray().contentEquals(aad)) { "bad aad" }
            return ciphertext.copyOfRange(1, ciphertext.size - aad.size)
                .map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }
    }
}
