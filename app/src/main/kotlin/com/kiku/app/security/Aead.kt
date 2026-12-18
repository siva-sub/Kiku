package com.kiku.app.security

/**
 * Authenticated encryption for secrets at rest. The Android implementation wraps a Keystore key;
 * tests use a deterministic fake. There is deliberately no method that returns the key itself.
 */
interface Aead {
    fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray
    fun open(ciphertext: ByteArray, aad: ByteArray): ByteArray
}

/** A stored secret failed authentication: tampered, truncated, or sealed under a key that is gone. */
class SecretIntegrityException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
