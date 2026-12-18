package com.kiku.pipeline.model

import java.io.File

/**
 * Compares the disk with the manifest and repairs the difference (ADR-0024 rule 2).
 *
 * Runs at start-up, after a crash, and on demand. It never deletes a blob it does not understand — it
 * **quarantines** it, because a digest mismatch after a 650 MB download is evidence of either a bad transfer or a
 * pinned URL that no longer serves the documented bytes, and only a person can tell those apart.
 */
internal class Reconciler(
    private val root: File,
    private val blobs: File,
    private val tmp: File,
    private val quarantine: File,
    private val manifest: Manifest,
    private val nowMs: () -> Long = System::currentTimeMillis
) {

    fun reconcile(): ReconcileReport {
        val adopted = mutableListOf<String>()
        val quarantined = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val staleTmp = mutableListOf<String>()

        val installedBySha = manifest.all().associateBy { it.sha256 }

        blobs.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            if (installedBySha.containsKey(dir.name)) return@forEach
            // A blob nobody claims: move it aside, keep the bytes for this session, let gc() reclaim them.
            val moved = runCatching { dir.renameTo(File(quarantine, "${dir.name}-${nowMs()}")) }.getOrDefault(false)
            if (moved) quarantined += dir.name else adopted += dir.name
        }

        manifest.all().forEach { record ->
            if (!File(File(blobs, record.sha256), PAYLOAD).exists()) missing += record.deliverableId
        }

        val installedIds = manifest.all().map { it.deliverableId }.toSet()
        tmp.listFiles()?.forEach { file ->
            val id = file.name.removeSuffix(".part")
            val tooOld = nowMs() - file.lastModified() > TMP_MAX_AGE_MS
            if (tooOld || installedIds.any { it.replace(Regex("[^A-Za-z0-9._-]"), "_") == id }) {
                if (file.delete()) staleTmp += file.name
            }
        }

        return ReconcileReport(adopted, quarantined, missing, staleTmp)
    }

    fun gc(keepIds: Set<String>, leasedIds: Set<String>): GcReport {
        val removed = mutableListOf<String>()
        val kept = mutableListOf<String>()
        var freed = 0L

        // Quarantine is evidence with a shelf life: reclamation is what stops it becoming a permanent leak.
        quarantine.listFiles()?.forEach { entry ->
            freed += entry.sizeRecursively()
            if (entry.deleteRecursively()) removed += "quarantine/${entry.name}"
        }

        manifest.all().forEach { record ->
            when {
                record.deliverableId in leasedIds -> kept += record.deliverableId
                record.deliverableId in keepIds -> Unit
                else -> {
                    val dir = File(blobs, record.sha256)
                    freed += dir.sizeRecursively()
                    if (dir.deleteRecursively()) {
                        manifest.remove(record.deliverableId)
                        removed += record.deliverableId
                    }
                }
            }
        }
        return GcReport(freed, removed, kept)
    }

    fun usage(): StorageUsage {
        val blobsBytes = blobs.listFiles()?.sumOf { it.sizeRecursively() } ?: 0L
        val tmpBytes = tmp.listFiles()?.sumOf { it.length() } ?: 0L
        val quarantined = quarantine.listFiles()?.sumOf { it.sizeRecursively() } ?: 0L
        return StorageUsage(
            blobsBytes = blobsBytes,
            tmpBytes = tmpBytes,
            freeBytes = root.usableSpace,
            installed = manifest.all().size,
            quarantinedBytes = quarantined
        )
    }

    /** Move bad bytes aside and stamp them with what was expected and what arrived. Returns the quarantine path. */
    fun quarantine(file: File, deliverableId: String, actualSha256: String): String? {
        quarantine.mkdirs()
        val target = File(quarantine, "${safe(deliverableId)}-$actualSha256")
        // Without this the rename lands the bad bytes *as* a file at the directory path, and the reason log
        // below then fails with "Not a directory" — losing both the evidence and the explanation.
        if (!target.mkdirs() && !target.isDirectory) return null
        val payload = File(target, "payload")
        if (payload.exists()) payload.delete()
        val moved = runCatching {
            file.renameTo(payload) || file.copyTo(payload, overwrite = true).let { file.delete(); true }
        }.getOrDefault(false)
        if (!moved) return null
        File(target, "reason.txt").writeText(
            "deliverable=$deliverableId\nactual=$actualSha256\nquarantinedAtMs=${nowMs()}\n"
        )
        return target.absolutePath
    }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun File.sizeRecursively(): Long =
        if (isFile) length() else listFiles()?.sumOf { it.sizeRecursively() } ?: 0L

    private companion object {
        const val PAYLOAD = "payload"
        const val TMP_MAX_AGE_MS = 24 * 60 * 60 * 1000L
    }
}
