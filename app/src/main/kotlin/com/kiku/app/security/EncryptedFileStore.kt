package com.kiku.app.security

import java.io.File
import java.io.FileOutputStream

/**
 * One opaque encrypted file per named secret, written atomically.
 *
 * The name is part of the associated data, so moving `ana.bin` onto `ben.bin` fails authentication
 * rather than silently returning Ana's voiceprint as Ben's. There is no `readAll`/`export` API: a
 * caller can only ask for one named secret at a time, which is what matching and provider egress need.
 */
class EncryptedFileStore(
    private val root: File,
    private val aead: Aead,
    private val scope: String
) {

    init {
        root.mkdirs()
    }

    fun write(name: String, plaintext: ByteArray) {
        requireName(name)
        val sealed = aead.seal(plaintext, aad(name))
        val target = file(name)
        val tmp = File(root, "${safe(name)}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(sealed)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.writeBytes(sealed)
            tmp.delete()
        }
    }

    @Suppress("TooGenericExceptionCaught") // Any AEAD implementation failure is one integrity outcome.
    fun read(name: String): ByteArray? {
        requireName(name)
        val file = file(name)
        if (!file.exists()) return null
        return try {
            aead.open(file.readBytes(), aad(name))
        } catch (error: RuntimeException) {
            throw SecretIntegrityException("$scope/$name failed authentication", error)
        }
    }

    fun has(name: String): Boolean = file(name).exists()

    fun delete(name: String): Boolean {
        requireName(name)
        return file(name).delete()
    }

    fun names(): List<String> = root.listFiles()
        ?.filter { it.isFile && it.name.endsWith(SUFFIX) }
        ?.map { it.name.removeSuffix(SUFFIX) }
        ?.sorted()
        .orEmpty()

    private fun file(name: String): File = File(root, safe(name) + SUFFIX)

    private fun aad(name: String): ByteArray = "$scope:$name".toByteArray(Charsets.UTF_8)

    private fun safe(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun requireName(name: String) {
        require(name.isNotBlank()) { "secret name must not be blank" }
        require(name == safe(name)) { "secret name must contain only A-Za-z0-9._-" }
    }

    private companion object {
        const val SUFFIX = ".bin"
    }
}
