package com.kiku.pipeline.model

import java.io.File

/**
 * One installed deliverable, as recorded on disk (ADR-0024).
 *
 * [sha256] is the digest of the **payload bytes as downloaded** — for a compressed release archive that is the
 * archive, not what it unpacks to. Unpacking is a separate phase with its own digest, so this record never lies
 * about what it verified.
 */
data class InstalledRecord(
    val deliverableId: String,
    val sha256: String,
    val downloadBytes: Long,
    val residentBytes: Long,
    val installedAtMs: Long,
    /** Where the blobs live: `internal` or the user-chosen volume's label (ADR-0024 rule 8). */
    val location: String = LOCATION_INTERNAL
) {
    companion object {
        const val LOCATION_INTERNAL = "internal"
    }
}

/**
 * The manifest: a tab-separated, append-free, atomic-write file.
 *
 * Deliberately **not JSON**: the pipeline module has no serialisation dependency, a line format cannot be
 * half-parsed into something plausible, and `diff` on two manifests is readable when a support case arrives.
 * Fields are tab-separated with tabs and newlines escaped, so a future field can be added on the end without
 * breaking older readers (they ignore the extra column).
 */
class Manifest(private val file: File) {

    private val records = mutableMapOf<String, InstalledRecord>()

    @Synchronized
    fun load(): Manifest {
        records.clear()
        if (!file.exists()) return this
        file.readLines().forEach { line ->
            if (line.isBlank() || line.startsWith("#")) return@forEach
            parse(line)?.let { records[it.deliverableId] = it }
        }
        return this
    }

    @Synchronized
    fun get(deliverableId: String): InstalledRecord? = records[deliverableId]

    @Synchronized
    fun all(): List<InstalledRecord> = records.values.toList()

    @Synchronized
    fun put(record: InstalledRecord) {
        records[record.deliverableId] = record
        flush()
    }

    @Synchronized
    fun remove(deliverableId: String): InstalledRecord? {
        val removed = records.remove(deliverableId)
        if (removed != null) flush()
        return removed
    }

    /** Write to `manifest.tsv.tmp` then rename, so a crash leaves the previous manifest intact. */
    private fun flush() {
        val tmp = File(file.parentFile, file.name + ".tmp")
        file.parentFile?.mkdirs()
        tmp.writeText(render())
        if (!tmp.renameTo(file)) {
            // Fall back to a copy so a filesystem that refuses rename still ends with a valid manifest.
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun render(): String = buildString {
        appendLine(HEADER)
        records.values.sortedBy { it.deliverableId }.forEach { r ->
            appendLine(
                listOf(
                    r.deliverableId, r.sha256, r.downloadBytes.toString(),
                    r.residentBytes.toString(), r.installedAtMs.toString(), r.location
                ).joinToString("\t") { escape(it) }
            )
        }
    }

    private fun parse(line: String): InstalledRecord? {
        val parts = line.split('\t').map { unescape(it) }
        if (parts.size < 6) return null
        val downloadBytes = parts[2].toLongOrNull() ?: return null
        val residentBytes = parts[3].toLongOrNull() ?: return null
        val installedAtMs = parts[4].toLongOrNull() ?: return null
        val sha = parts[1]
        if (!sha.matches(SHA)) return null
        return InstalledRecord(parts[0], sha, downloadBytes, residentBytes, installedAtMs, parts[5])
    }

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unescape(value: String): String =
        value.replace("\\n", "\n").replace("\\t", "\t").replace("\\\\", "\\")

    private companion object {
        const val HEADER = "# kiku manifest v1 — id, sha256, downloadBytes, residentBytes, installedAtMs, location"
        val SHA = Regex("[0-9a-f]{64}")
    }
}
