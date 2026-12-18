package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.FitBudget

/**
 * Where a deliverable is, from the store's point of view (ADR-0024).
 *
 * [Corrupt] and [Absent] are deliberately different: a bad digest means the bytes we have are wrong and must
 * be quarantined; a missing file means nothing is wrong and the deliverable simply needs downloading again.
 * Collapsing them is how apps end up deleting good models or re-downloading 650 MB over a dead card.
 */
sealed interface DownloadState {
    data object Absent : DownloadState

    data class Downloading(
        val bytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long,
        /** False when the server ignored `Range`, so the next attempt restarts from zero. */
        val resumable: Boolean
    ) : DownloadState

    /** Bytes are complete; the digest is being checked. The file is not usable yet. */
    data object Verifying : DownloadState

    data class Installed(val sha256: String, val path: String, val installedAtMs: Long) : DownloadState

    /** Digest mismatch. The bad blob is moved out of the way, never silently deleted (it is evidence). */
    data class Corrupt(val expected: String, val actual: String?, val quarantinePath: String?) : DownloadState

    /** Transport or storage failure. [retryable] distinguishes "try again" from "this will keep failing". */
    data class Failed(val code: FailureCode, val message: String, val retryable: Boolean) : DownloadState
}

enum class FailureCode {
    OFFLINE,
    HTTP_ERROR,
    SHORT_READ,
    CHECKSUM_MISMATCH,
    OUT_OF_SPACE,
    DOES_NOT_FIT,
    STORAGE_UNAVAILABLE,
    CANCELLED,
    UNKNOWN
}

/**
 * A pinned handle on an installed deliverable (ADR-0024).
 *
 * While a lease is open the bytes cannot be collected, moved or re-verified away. The lease is
 * `AutoCloseable` so `use { }` is the only sane way to hold one, and every lease is registered with
 * [com.kiku.pipeline.session.SessionResources] so a crash or a cancelled session cannot leak one.
 */
interface DeliverableLease : AutoCloseable {
    val deliverableId: String

    /** Absolute path to the deliverable's immutable directory. Valid only until [close]. */
    val path: String

    val sha256: String
}

sealed interface InstallResult {
    data class Installed(val sha256: String, val path: String, val bytes: Long) : InstallResult

    /** The fit budget refused it before a byte was transferred (ADR-0005). */
    data class DoesNotFit(val reason: String) : InstallResult

    /** Enough RAM, not enough disk. [needBytes] is what would have to be freed (ADR-0024). */
    data class NeedsSpace(val needBytes: Long, val freeBytes: Long) : InstallResult

    data class Failed(val code: FailureCode, val message: String) : InstallResult

    data object Cancelled : InstallResult
}

data class StorageUsage(
    val blobsBytes: Long,
    val tmpBytes: Long,
    val freeBytes: Long,
    val installed: Int,
    /** Bytes held by quarantined blobs, which the next [DeliverableStore.gc] reclaims. */
    val quarantinedBytes: Long
)

/** What a reconcile found on disk that the manifest did not expect, or the reverse (ADR-0024). */
data class ReconcileReport(
    val adopted: List<String>,
    val quarantined: List<String>,
    val missing: List<String>,
    val staleTmpDeleted: List<String>
) {
    val clean: Boolean get() = quarantined.isEmpty() && missing.isEmpty() && staleTmpDeleted.isEmpty()
}

data class GcReport(val freedBytes: Long, val removed: List<String>, val keptLeased: List<String>)

/**
 * The only component that writes model bytes to disk (ADR-0024).
 *
 * The invariants it must hold, in order of how much damage breaking them causes:
 *
 * 1. **A blob is immutable and content-addressed.** `blobs/<sha256>/…`; the path is derived from the digest,
 *    never stored as free text. Nothing rewrites a blob in place.
 * 2. **Install is atomic.** Download to `tmp/<id>.part` → stream-verify the digest → `fsync` → `rename` into
 *    `blobs/<sha256>` → only then append the manifest entry (itself written `manifest.json.tmp` → rename).
 *    A crash therefore leaves a `.part` or nothing — never a half-installed deliverable that later loads as
 *    garbage.
 * 3. **One `.part` per deliverable, in `tmp/`, nowhere else.** No scratch files in the model directory, no
 *    files named after URLs.
 * 4. **The manifest is the only source of truth.** [reconcile] runs at start-up and after any crash: a blob
 *    with no entry is quarantined, an entry with no blob is [DownloadState.Corrupt], and every `.part` older
 *    than the policy's age is deleted.
 * 5. **Nothing is deleted while leased.** [gc] skips leased ids and reports them instead of removing them.
 * 6. **One transfer at a time.** Big models on a phone network do not benefit from parallelism, and a single
 *    queue makes cancellation and progress honest.
 * 7. **Cancellation is a state, not an exception escaping to the UI.** [cancel] stops the transfer and leaves
 *    at most a resumable `.part`; a cancelled install reports [InstallResult.Cancelled].
 */
interface DeliverableStore {

    fun state(deliverableId: String): DownloadState

    fun usage(): StorageUsage

    /**
     * Download, verify and install, after checking the fit budget and free space.
     *
     * Resumable: a `.part` from a previous attempt continues with `Range` when the server supports it, and
     * restarts cleanly when it does not. [onProgress] receives 0..1 and never decreases within one attempt.
     */
    suspend fun install(
        deliverable: Deliverable,
        budget: FitBudget,
        onProgress: (DownloadState) -> Unit = {}
    ): InstallResult

    /** Re-hash an installed deliverable. Cheap enough to run overnight; never on the critical path. */
    suspend fun verify(deliverableId: String): DownloadState

    /** Take a lease, or null when nothing is installed. Leases must be closed. */
    fun lease(deliverableId: String): DeliverableLease?

    /** True while a lease is open. Pack deletion uses this to refuse before removing any constituent file. */
    fun isLeased(deliverableId: String): Boolean = false

    fun cancel(deliverableId: String)

    /** Explicit user deletion. Refuses while leased and says why. */
    fun delete(deliverableId: String): Boolean

    /** Reconcile disk against the manifest. Called at start-up and after a crash (ADR-0024). */
    fun reconcile(): ReconcileReport

    /** Reclaim quarantined and unreferenced blobs. Never touches leased or currently-selected models. */
    fun gc(keepIds: Set<String>): GcReport
}
