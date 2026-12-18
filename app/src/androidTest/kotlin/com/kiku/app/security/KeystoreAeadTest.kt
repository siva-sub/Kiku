package com.kiku.app.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** The real Android Keystore path: non-exportable AES-GCM, AAD binding, and tamper rejection. */
@RunWith(AndroidJUnit4::class)
class KeystoreAeadTest {

    private val alias = "kiku.test.aead.${UUID.randomUUID()}"
    private val aead = KeystoreAead(alias)

    @After
    fun cleanUp() {
        aead.deleteKey()
    }

    @Test
    fun sealsAndOpensWithAssociatedData() {
        val sealed = aead.seal("voiceprint".toByteArray(), "speaker:ana".toByteArray())
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("voiceprint"))
        assertTrue(aead.open(sealed, "speaker:ana".toByteArray()).contentEquals("voiceprint".toByteArray()))
    }

    @Test
    fun rejectsTheWrongAssociatedData() {
        val sealed = aead.seal("voiceprint".toByteArray(), "speaker:ana".toByteArray())
        try {
            aead.open(sealed, "speaker:ben".toByteArray())
            throw AssertionError("expected an authentication failure")
        } catch (expected: SecretIntegrityException) {
            assertTrue(expected.message.orEmpty().contains("authentication"))
        }
    }

    @Test
    fun rejectsATamperedCiphertext() {
        val sealed = aead.seal("voiceprint".toByteArray(), "speaker:ana".toByteArray())
        sealed[sealed.size - 1] = (sealed.last().toInt() xor 0xFF).toByte()
        try {
            aead.open(sealed, "speaker:ana".toByteArray())
            throw AssertionError("expected an authentication failure")
        } catch (expected: SecretIntegrityException) {
            assertTrue(expected.message.orEmpty().contains("authentication"))
        }
    }

    @Test
    fun aDeletedKeyCannotOpenExistingCiphertext() {
        val sealed = aead.seal("voiceprint".toByteArray(), "speaker:ana".toByteArray())
        aead.deleteKey()
        try {
            aead.open(sealed, "speaker:ana".toByteArray())
            throw AssertionError("a new key must not decrypt the old ciphertext")
        } catch (expected: SecretIntegrityException) {
            assertTrue(expected.message.orEmpty().contains("authentication"))
        }
    }
}
