package com.kiku.app.models

import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** ORT takes a path. Publish a pinned, app-private copy only after streaming verification. */
internal class QualityAsset(private val name: String, private val size: Long, private val sha256: String) {
    @Synchronized fun materialize(directory: File, open: () -> InputStream): File {
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, "$name-$sha256.onnx")
        if (file.isFile && file.length() == size && matches(file)) return file
        val stage = File.createTempFile("model-", ".partial", directory)
        try {
            open().use { input ->
                stage.outputStream().use { output -> check(input.copyTo(output, BUFFER) == size) }
            }
            check(matches(stage)) { "Separation model failed verification" }
            check(stage.renameTo(file)) { "Cannot store verified separation model" }
            return file
        } finally {
            stage.delete()
        }
    }

    private fun matches(file: File): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { source ->
            val buffer = ByteArray(BUFFER)
            while (source.read(buffer) != -1) { /* streaming digest */ }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    private companion object { const val BUFFER = 128 * 1024 }
}
