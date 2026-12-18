package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * How bytes travel and become a verified blob (ADR-0024).
 *
 * Split out of [FileSystemDeliverableStore] so that each half stays readable: this class owns *one transfer*
 * — resume, restart, digest, quarantine, atomic rename — while the store owns *what the app knows* about
 * deliverables (state, leases, catalogue, garbage collection). Neither half reaches into the other's job.
 */
internal class Transfer(
    private val fetcher: Fetcher,
    private val blobs: File,
    private val tmp: File,
    private val manifest: Manifest,
    private val reconciler: Reconciler,
    private val nowMs: () -> Long,
    private val onProgress: (String, DownloadState) -> Unit,
    private val onFailed: (String, DownloadState.Failed) -> Unit,
    private val onCorrupt: (String, DownloadState.Corrupt) -> Unit,
    private val onSucceeded: (String) -> Unit
) {

    suspend fun run(deliverable: Deliverable, cancelled: AtomicBoolean): InstallResult {
        val part = File(tmp, safeName(deliverable.id) + PART_SUFFIX)
        val digest = MessageDigest.getInstance("SHA-256")
        var offset = if (part.exists()) part.length() else 0L
        if (offset > 0) digestPrefix(part, digest) // seed the digest so a resume verifies the whole file

        var (outcome, written) = attempt(deliverable, part, offset, digest, cancelled)
        if (outcome is FetchOutcome.RestartRequired && offset > 0) {
            // The server ignored Range: discard the prefix rather than concatenating two different transfers.
            part.delete()
            digest.reset()
            offset = 0
            val restarted = attempt(deliverable, part, 0, digest, cancelled)
            outcome = restarted.first
            written = restarted.second
        }
        return toResult(deliverable, part, digest, outcome, written)
    }

    /** Re-hash an installed deliverable; quarantines it and drops the manifest line when the bytes are wrong. */
    suspend fun verify(deliverableId: String): DownloadState = withContext(Dispatchers.IO) {
        val record = manifest.get(deliverableId) ?: return@withContext DownloadState.Absent
        val payload = payloadOf(record.sha256)
        if (!payload.exists()) {
            val missing = DownloadState.Corrupt(record.sha256, null, null)
            onCorrupt(deliverableId, missing)
            return@withContext missing
        }
        val actual = sha256Of(payload)
        if (actual == record.sha256) {
            DownloadState.Installed(record.sha256, payload.absolutePath, record.installedAtMs)
        } else {
            val quarantinePath = reconciler.quarantine(payload, deliverableId, actual)
            manifest.remove(deliverableId)
            val corrupt = DownloadState.Corrupt(record.sha256, actual, quarantinePath)
            onCorrupt(deliverableId, corrupt)
            corrupt
        }
    }

    private suspend fun attempt(
        deliverable: Deliverable,
        part: File,
        startAt: Long,
        digest: MessageDigest,
        cancelled: AtomicBoolean
    ): Pair<FetchOutcome, Long> {
        var written = startAt
        val startedAt = nowMs()
        val outcome = FileOutputStream(part, startAt > 0).use { out ->
            val sink = ChunkSink { buffer, length ->
                val wrote = runCatching { out.write(buffer, 0, length) }.isSuccess
                if (wrote) {
                    digest.update(buffer, 0, length)
                    written += length
                }
                wrote
            }
            fetcher.fetch(
                url = deliverable.pinnedUrl,
                offset = startAt,
                sink = sink,
                onProgress = { bytes, total ->
                    val elapsed = (nowMs() - startedAt).coerceAtLeast(1L)
                    val speed = if (bytes <= 0) 0L else bytes * 1_000L / elapsed
                    val state = DownloadState.Downloading(bytes, total, speed, startAt > 0)
                    onProgress(deliverable.id, state)
                },
                shouldContinue = { !cancelled.get() }
            ).also { out.fd.sync() }
        }
        return outcome to written
    }

    private fun toResult(
        deliverable: Deliverable,
        part: File,
        digest: MessageDigest,
        outcome: FetchOutcome,
        written: Long
    ): InstallResult = when (outcome) {
        is FetchOutcome.Cancelled -> {
            // A cancelled transfer is resumable, so it is a *named* state: the UI can offer "continue" instead
            // of pretending nothing happened and silently starting from zero next time.
            val message = "cancelled at $written of ${deliverable.downloadBytes} bytes"
            fail(deliverable, FailureCode.CANCELLED, message, retryable = true)
            InstallResult.Cancelled
        }

        is FetchOutcome.HttpError -> fail(
            deliverable, FailureCode.HTTP_ERROR, outcome.message, outcome.code >= 500 || outcome.code == 429
        )

        is FetchOutcome.NetworkError -> fail(deliverable, FailureCode.OFFLINE, outcome.message, true)
        is FetchOutcome.Partial -> fail(deliverable, FailureCode.SHORT_READ, outcome.reason, true)
        FetchOutcome.RestartRequired -> fail(deliverable, FailureCode.SHORT_READ, "server refused Range", true)
        is FetchOutcome.Completed -> if (written != deliverable.downloadBytes) {
            // The catalogue size is part of the pin. A short or over-long transfer is not a checksum
            // mismatch yet; keep a short part resumable, but discard bytes that can never become the file.
            if (written > deliverable.downloadBytes) part.delete()
            fail(
                deliverable,
                FailureCode.SHORT_READ,
                "expected ${deliverable.downloadBytes} bytes, received $written",
                retryable = true
            )
        } else {
            finish(deliverable, part, digest, written)
        }
    }

    private fun finish(deliverable: Deliverable, part: File, digest: MessageDigest, written: Long): InstallResult {
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != deliverable.sha256) {
            val quarantinePath = reconciler.quarantine(part, deliverable.id, actual)
            onCorrupt(deliverable.id, DownloadState.Corrupt(deliverable.sha256, actual, quarantinePath))
            return InstallResult.Failed(
                FailureCode.CHECKSUM_MISMATCH,
                "expected ${deliverable.sha256}, got $actual"
            )
        }

        val target = payloadOf(deliverable.sha256)
        target.parentFile?.mkdirs()
        // Identical content already present: keep the newest bytes rather than failing the install.
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }

        manifest.put(
            InstalledRecord(
                deliverableId = deliverable.id,
                sha256 = deliverable.sha256,
                downloadBytes = written,
                residentBytes = deliverable.residentBytes,
                installedAtMs = nowMs()
            )
        )
        onSucceeded(deliverable.id)
        return InstallResult.Installed(deliverable.sha256, target.absolutePath, written)
    }

    private fun fail(
        deliverable: Deliverable,
        code: FailureCode,
        message: String,
        retryable: Boolean
    ): InstallResult {
        onFailed(deliverable.id, DownloadState.Failed(code, message, retryable))
        return InstallResult.Failed(code, message)
    }

    private fun payloadOf(sha256: String): File = File(File(blobs, sha256), PAYLOAD)

    private fun digestPrefix(file: File, digest: MessageDigest) {
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digestPrefix(file, digest)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val PAYLOAD = "payload"
        const val PART_SUFFIX = ".part"
        const val BUFFER_BYTES = 64 * 1024

        fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
