package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.FitBudget
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The only writer of model bytes (ADR-0024).
 *
 * Invariants, in the order breaking them hurts: blobs are immutable and content-addressed; install is atomic
 * (`tmp/<id>.part` → verify → rename); one `.part` per deliverable; the manifest is the only source of truth and
 * is reconciled at start-up; nothing is deleted while leased; one transfer at a time.
 *
 * The transfer machinery lives in [Transfer]; this class owns what the app *knows* — state, leases, space and
 * collection. Free of Android types, so it is testable on a plain JVM and the network client stays in one place
 * in the app (ADR-0022 rule 3).
 */
class FileSystemDeliverableStore(
    private val root: File,
    private val fetcher: Fetcher,
    private val nowMs: () -> Long = System::currentTimeMillis
) : DeliverableStore {

    private val manifest = Manifest(File(root, MANIFEST_NAME)).load()
    private val blobs = File(root, "blobs")
    private val tmp = File(root, "tmp")
    private val quarantine = File(root, "quarantine")
    private val reconciler = Reconciler(root, blobs, tmp, quarantine, manifest)

    /** Rule 6: one transfer at a time. */
    private val transferLock = Mutex()

    private val cancellations = ConcurrentHashMap<String, AtomicBoolean>()
    /** A cancel that arrived before the transfer started; consumed by the next install attempt. */
    private val preCancelled = ConcurrentHashMap.newKeySet<String>()
    private val leases = ConcurrentHashMap<String, Int>()
    private val corrupt = ConcurrentHashMap<String, DownloadState.Corrupt>()
    private val failures = ConcurrentHashMap<String, DownloadState.Failed>()
    private val progress = ConcurrentHashMap<String, DownloadState>()

    private val transfer = Transfer(
        fetcher = fetcher,
        blobs = blobs,
        tmp = tmp,
        manifest = manifest,
        reconciler = reconciler,
        nowMs = nowMs,
        onProgress = { id, state -> progress[id] = state },
        onFailed = { id, state -> failures[id] = state },
        onCorrupt = { id, state -> corrupt[id] = state },
        onSucceeded = { id ->
            corrupt.remove(id)
            failures.remove(id)
        }
    )

    init {
        root.mkdirs()
        blobs.mkdirs()
        tmp.mkdirs()
        quarantine.mkdirs()
        // Rule 2: reconcile before anyone can ask for state, so no caller ever sees the previous crash's mess.
        reconciler.reconcile().missing.forEach { id ->
            corrupt[id] = DownloadState.Corrupt(manifest.get(id)?.sha256 ?: "", null, null)
        }
    }

    override fun state(deliverableId: String): DownloadState {
        val record = manifest.get(deliverableId)
        if (record != null) {
            val payload = File(File(blobs, record.sha256), PAYLOAD)
            return if (payload.exists()) {
                DownloadState.Installed(record.sha256, payload.absolutePath, record.installedAtMs)
            } else {
                DownloadState.Corrupt(record.sha256, null, null)
            }
        }
        progress[deliverableId]?.let { return it }
        corrupt[deliverableId]?.let { return it }
        failures[deliverableId]?.let { return it }
        return DownloadState.Absent
    }

    override fun usage(): StorageUsage = reconciler.usage()

    override suspend fun install(
        deliverable: Deliverable,
        budget: FitBudget,
        onProgress: (DownloadState) -> Unit
    ): InstallResult {
        if (isLeased(deliverable.id)) {
            // Replacing bytes under a live native session is exactly the crash ADR-0024's lease prevents.
            return InstallResult.Failed(FailureCode.STORAGE_UNAVAILABLE, "deliverable is in use by a lease")
        }
        if (!budget.fits(deliverable)) {
            return InstallResult.DoesNotFit(budget.reasonIfNotFits(deliverable) ?: "does not fit the fit budget")
        }
        val required = deliverable.downloadBytes + SLACK_BYTES
        val free = root.usableSpace
        if (free in 1 until required) {
            return InstallResult.NeedsSpace(needBytes = required, freeBytes = free)
        }

        return transferLock.withLock {
            if (preCancelled.remove(deliverable.id)) {
                return@withLock InstallResult.Cancelled
            }
            val cancelled = cancellations.computeIfAbsent(deliverable.id) { AtomicBoolean(false) }
            cancelled.set(false)
            val reporting: (DownloadState) -> Unit = { state ->
                onProgress(state)
            }
            try {
                transfer.run(deliverable, cancelled).also { reporting(state(deliverable.id)) }
            } finally {
                cancellations.remove(deliverable.id)
                progress.remove(deliverable.id)
            }
        }
    }

    override suspend fun verify(deliverableId: String): DownloadState = transfer.verify(deliverableId)

    override fun lease(deliverableId: String): DeliverableLease? {
        val installed = state(deliverableId) as? DownloadState.Installed ?: return null
        leases.merge(deliverableId, 1, Int::plus)
        return object : DeliverableLease {
            override val deliverableId = deliverableId
            override val path = installed.path
            override val sha256 = installed.sha256
            override fun close() {
                leases.computeIfPresent(deliverableId) { _, count -> if (count <= 1) null else count - 1 }
            }
        }
    }

    override fun cancel(deliverableId: String) {
        val active = cancellations[deliverableId]
        if (active != null) active.set(true) else preCancelled.add(deliverableId)
    }

    override fun isLeased(deliverableId: String): Boolean = (leases[deliverableId] ?: 0) > 0

    override fun delete(deliverableId: String): Boolean {
        if ((leases[deliverableId] ?: 0) > 0) return false
        val record = manifest.remove(deliverableId) ?: return false
        File(File(blobs, record.sha256), PAYLOAD).parentFile?.deleteRecursively()
        File(tmp, safeName(deliverableId) + ".part").delete()
        corrupt.remove(deliverableId)
        failures.remove(deliverableId)
        return true
    }

    /** Why [delete] refused, for the UI. Null when nothing is holding the deliverable. */
    fun deleteRefusalReason(deliverableId: String): String? =
        (leases[deliverableId] ?: 0).takeIf { it > 0 }?.let { "$deliverableId is in use by $it open lease(s)" }

    override fun reconcile(): ReconcileReport = reconciler.reconcile()

    override fun gc(keepIds: Set<String>): GcReport =
        reconciler.gc(keepIds, leases.filterValues { it > 0 }.keys)

    private companion object {
        const val MANIFEST_NAME = "manifest.tsv"
        const val PAYLOAD = "payload"

        /** Room for the manifest and a second `.part` while a rename settles. */
        const val SLACK_BYTES = 64L * 1024 * 1024

        fun safeName(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
