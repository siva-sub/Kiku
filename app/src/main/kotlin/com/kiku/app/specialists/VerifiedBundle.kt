package com.kiku.app.specialists

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal data class SpecialistPin(val id: String, val size: Long, val sha256: String)

/**
 * Reads only the pinned prefix of the distribution. Never trusts member paths, sizes or a supplied manifest.
 * Each part is small enough for older Android zip readers. Publication is a same-filesystem directory rename.
 * Caller serializes on the specialist IO dispatcher; inference uses immutable private files after admission.
 */
internal class VerifiedBundle(
    private val root: File,
    private val pins: List<SpecialistPin>,
    private val partBytes: Int = 512 * 1024 * 1024,
) {
    private val installed = File(root, "ready")
    private val staged = File(root, "incoming")
    private val verified = mutableSetOf<String>()
    val size = pins.sumOf { it.size }

    fun ready(): Boolean = pins.all { File(installed, it.id).length() == it.size }

    fun requireFile(id: String, checkActive: () -> Unit = {}): File {
        val pin = requireNotNull(pins.singleOrNull { it.id == id })
        val file = File(installed, id)
        check(ready()) { "Import the Kiku bundle in Settings → Models & storage first." }
        if (id !in verified) {
            if (file.digest(checkActive) != pin.sha256) {
                file.delete()
                verified.clear()
                error("The specialist pack is damaged. Import the Kiku bundle again.")
            }
            verified.add(id)
        }
        return file
    }

    private fun File.digest(checkActive: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        inputStream().use { input ->
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n == -1) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.hex()
    }

    fun install(source: InputStream, progress: (Long) -> Unit) {
        if (ready()) return
        validate(!staged.exists() || staged.deleteRecursively(), "Cannot clear incomplete import")
        validate(staged.mkdirs(), "Cannot prepare model storage")
        try {
            validate(root.usableSpace >= size + BUFFER, "Not enough free storage")
            ZipInputStream(source.buffered(BUFFER)).use { zip ->
                val buffer = ByteArray(BUFFER)
                var offset = 0L
                for (pin in pins) {
                    unpack(zip, pin, buffer) { progress(offset + it) }
                    offset += pin.size
                }
            }
            validate(!installed.exists() || installed.deleteRecursively(), "Cannot repair model storage")
            validate(staged.renameTo(installed), "Cannot publish models")
            verified.addAll(pins.map { it.id })
        } finally {
            if (staged.exists()) staged.deleteRecursively()
        }
    }

    private fun unpack(zip: ZipInputStream, pin: SpecialistPin, buffer: ByteArray, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileOutputStream(File(staged, pin.id)).use { output ->
            var offset = 0L
            var index = 0
            while (offset < pin.size) {
                val n = minOf(partBytes.toLong(), pin.size - offset).toInt()
                zip.copyPart("models/${pin.id}.${index++}", n, buffer) { count ->
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    offset += count
                    progress(offset)
                }
            }
            output.fd.sync()
        }
        validate(digest.hex() == pin.sha256, "The specialist digest does not match")
    }

    private fun ZipInputStream.copyPart(name: String, size: Int, buffer: ByteArray, consume: (Int) -> Unit) {
        validate(nextEntry?.name == name, "Select the original all-in-one Kiku ZIP")
        var left = size
        while (left > 0) {
            val n = read(buffer, 0, minOf(left, buffer.size))
            validate(n >= 1, "Incomplete model part")
            consume(n)
            left -= n
        }
        validate(read() == -1, "Invalid part length")
        closeEntry()
    }

    private fun validate(ok: Boolean, message: String) {
        if (!ok) throw IOException(message)
    }

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    private companion object { const val BUFFER = 256 * 1024 }
}
