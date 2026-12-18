package com.kiku.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The file half of the secret store: opaque bytes, atomic writes, AAD-bound names, and tamper detection. */
class EncryptedFileStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val aead = XorAead()

    private fun store() = EncryptedFileStore(folder.newFolder("secure"), aead, "test")

    @Test
    fun `writes and reads one named secret`() {
        val store = store()
        store.write("ana", "voice".toByteArray())
        assertEquals("voice", store.read("ana")?.toString(Charsets.UTF_8))
        assertTrue(store.has("ana"))
        assertNull(store.read("ben"))
    }

    @Test
    fun `the file is opaque and a tampered byte is rejected`() {
        val root = folder.newFolder("secure")
        val store = EncryptedFileStore(root, aead, "test")
        store.write("ana", "biometric".toByteArray())
        val file = File(root, "ana.bin")
        assertFalse(file.readBytes().toString(Charsets.UTF_8).contains("biometric"))
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 0xFF).toByte()
        file.writeBytes(bytes)
        assertThrows(SecretIntegrityException::class.java) { store.read("ana") }
    }

    @Test
    fun `a secret moved to another name fails authentication`() {
        val root = folder.newFolder("secure")
        val store = EncryptedFileStore(root, aead, "test")
        store.write("ana", "ana voice".toByteArray())
        File(root, "ana.bin").copyTo(File(root, "ben.bin"))
        assertThrows(SecretIntegrityException::class.java) { store.read("ben") }
    }

    @Test
    fun `names cannot escape the directory`() {
        val store = store()
        assertThrows(IllegalArgumentException::class.java) { store.write("../escape", byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { store.read("a/b") }
    }

    @Test
    fun `delete removes only the named secret`() {
        val store = store()
        store.write("ana", byteArrayOf(1))
        store.write("ben", byteArrayOf(2))
        assertTrue(store.delete("ana"))
        assertFalse(store.has("ana"))
        assertTrue(store.has("ben"))
        assertNotNull(store.read("ben"))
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
