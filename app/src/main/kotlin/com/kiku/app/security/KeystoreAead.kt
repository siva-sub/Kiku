package com.kiku.app.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM sealed by a non-exportable Android Keystore key (ADR-0021/0022).
 *
 * The stored form is `[version:1][iv:12][ciphertext]`; the key never leaves the Keystore and there is
 * no backup/export path. Authentication failure is a [SecretIntegrityException], never a plaintext
 * fallback.
 */
class KeystoreAead(private val keyAlias: String = "kiku.aead.v1") : Aead {

    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    override fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return byteArrayOf(VERSION) + cipher.iv + ciphertext
    }

    // Cipher/Keystore report a bad tag, a missing key and malformed parameters through different exceptions.
    @Suppress("TooGenericExceptionCaught")
    override fun open(ciphertext: ByteArray, aad: ByteArray): ByteArray {
        if (ciphertext.size < 1 + IV_BYTES || ciphertext[0] != VERSION) {
            throw SecretIntegrityException("unsupported encrypted secret format")
        }
        val iv = ciphertext.copyOfRange(1, 1 + IV_BYTES)
        val body = ciphertext.copyOfRange(1 + IV_BYTES, ciphertext.size)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(body)
        } catch (error: GeneralSecurityException) {
            throw SecretIntegrityException("keystore secret failed authentication", error)
        } catch (error: RuntimeException) {
            throw SecretIntegrityException("keystore secret failed authentication", error)
        }
    }

    /** Used by the explicit "delete all speaker data" action; it never returns key material. */
    fun deleteKey() {
        if (keyStore.containsAlias(keyAlias)) keyStore.deleteEntry(keyAlias)
    }

    private fun key(): SecretKey {
        if (!keyStore.containsAlias(keyAlias)) generate()
        return keyStore.getKey(keyAlias, null) as SecretKey
    }

    private fun generate() {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build()
        )
        generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val VERSION: Byte = 1
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
