package com.kiku.app.files

import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** Never overwrite a previously granted URI with a different export, even for the same meeting. */
internal class ShareCache(cache: File) {
    private val directory = File(cache, "exports")

    fun prune() {
        val cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(24)
        directory.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    fun stage(format: ExportFormat, write: (OutputStream) -> Unit): File {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot prepare a copy to share" }
        prune()
        val suffix = format.fileName.substringAfterLast('.')
        val copy = File.createTempFile("share-", ".$suffix", directory)
        var ready = false
        try {
            copy.outputStream().use(write)
            ready = true
            return copy
        } finally {
            if (!ready) copy.delete()
        }
    }
}
