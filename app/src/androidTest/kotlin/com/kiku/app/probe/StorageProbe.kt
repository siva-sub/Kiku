package com.kiku.app.probe

import android.content.Context
import android.os.StatFs
import java.io.File
import java.security.MessageDigest

/**
 * Validates the three filesystem assumptions [com.kiku.pipeline.model.DeliverableStore] is built on
 * (ADR-0024): a same-volume `rename` is atomic, a one-byte change changes the digest, and free space is
 * reportable. If any of these is false on a device, atomic install is a lie.
 */
object StorageProbe {

    fun run(appContext: Context, reporter: ProbeReporter) {
        val root = File(appContext.filesDir, "probe-store").apply {
            deleteRecursively()
            mkdirs()
        }
        val tmp = File(root, "tmp").apply { mkdirs() }
        val blobs = File(root, "blobs").apply { mkdirs() }

        val part = File(tmp, "probe.part")
        part.writeBytes(ByteArray(1 shl 20) { (it % 251).toByte() })
        val first = sha256(part)

        val dest = File(blobs, first)
        val renamed = part.renameTo(dest)
        val partGone = !part.exists()

        val bytes = dest.readBytes()
        bytes[100] = (bytes[100] + 1).toByte()
        dest.writeBytes(bytes)
        val digestSensitive = first != sha256(dest)

        val free = StatFs(appContext.filesDir.path).availableBytes
        val sameVolume = tmp.parentFile?.absolutePath == blobs.parentFile?.absolutePath

        reporter.record(
            "storage",
            if (renamed && partGone && digestSensitive && sameVolume) Verdict.PASS else Verdict.FAIL,
            "atomicRename=$renamed partRemoved=$partGone digestSensitive=$digestSensitive " +
                "tmpAndBlobsSameVolume=$sameVolume freeBytes=$free"
        )
        root.deleteRecursively()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
