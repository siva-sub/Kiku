package com.kiku.pipeline.model

import com.kiku.core.FitBudget
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** The observable state of a pack. A partial install is named, never reported as ready. */
sealed interface PackState {
    data object Absent : PackState
    data class Downloading(
        val packId: String,
        val artifactId: String,
        val fileIndex: Int,
        val fileCount: Int,
        val bytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long,
        val resumable: Boolean
    ) : PackState
    data object Verifying : PackState
    data class Installed(val packId: String, val bytes: Long) : PackState
    data class Partial(val missing: List<String>, val installed: List<String>) : PackState
    data class Corrupt(
        val artifactId: String,
        val expected: String,
        val actual: String?,
        val quarantinePath: String?
    ) : PackState
    data class Failed(val code: FailureCode, val message: String, val retryable: Boolean) : PackState
    data object Cancelled : PackState
}

sealed interface PackInstallResult {
    data class Installed(
        val packId: String,
        val shaByArtifact: Map<String, String>,
        val bytes: Long
    ) : PackInstallResult
    data class DoesNotFit(val reason: String) : PackInstallResult
    data class NeedsSpace(val needBytes: Long, val freeBytes: Long) : PackInstallResult
    data class Failed(val code: FailureCode, val message: String) : PackInstallResult
    data object Cancelled : PackInstallResult
}

/**
 * Installs and leases a [ModelPack] without becoming a second byte writer.
 *
 * Every fit and free-space check happens before the first artifact's first byte, cancellation reaches
 * the one transfer the store owns, and a pack lease holds every constituent file until the caller
 * closes it (ADR-0005, ADR-0024). The store still downloads, verifies and renames each file.
 */
class PackInstaller(private val store: DeliverableStore) {

    private val installLock = Mutex()

    fun state(pack: ModelPack): PackState {
        val states = pack.artifacts.map { it.deliverable.id to store.state(it.deliverable.id) }
        states.firstOrNull { it.second is DownloadState.Corrupt }?.let { (id, state) ->
            val corrupt = state as DownloadState.Corrupt
            return PackState.Corrupt(id, corrupt.expected, corrupt.actual, corrupt.quarantinePath)
        }
        states.firstOrNull { it.second is DownloadState.Failed }?.let { (_, state) ->
            val failed = state as DownloadState.Failed
            return PackState.Failed(failed.code, failed.message, failed.retryable)
        }
        if (states.all { it.second is DownloadState.Installed }) {
            return PackState.Installed(pack.id, pack.downloadBytes)
        }
        val installed = states.filter { it.second is DownloadState.Installed }.map { it.first }
        val missing = states.filterNot { it.second is DownloadState.Installed }.map { it.first }
        return if (installed.isEmpty()) PackState.Absent else PackState.Partial(missing, installed)
    }

    suspend fun install(
        pack: ModelPack,
        budget: FitBudget,
        onProgress: (PackState) -> Unit = {}
    ): PackInstallResult = installLock.withLock {
        fitReason(pack, budget)?.let { return PackInstallResult.DoesNotFit(it) }
        val pending = pack.artifacts.filterNot { store.state(it.deliverable.id) is DownloadState.Installed }
        if (pending.isEmpty()) {
            onProgress(PackState.Installed(pack.id, pack.downloadBytes))
            return@withLock installedResult(pack)
        }
        val need = pending.sumOf { it.deliverable.downloadBytes } + SLACK_BYTES
        val free = store.usage().freeBytes
        if (free in 1 until need) return PackInstallResult.NeedsSpace(need, free)

        for ((index, artifact) in pending.withIndex()) {
            onProgress(
                PackState.Downloading(
                    packId = pack.id,
                    artifactId = artifact.deliverable.id,
                    fileIndex = index + 1,
                    fileCount = pending.size,
                    bytes = 0,
                    totalBytes = artifact.deliverable.downloadBytes,
                    bytesPerSecond = 0,
                    resumable = false
                )
            )
            val result = store.install(artifact.deliverable, budget) { download ->
                onProgress(progress(pack, artifact.deliverable.id, index, pending.size, download))
            }
            when (result) {
                is InstallResult.Installed -> Unit
                is InstallResult.DoesNotFit -> return PackInstallResult.DoesNotFit(result.reason)
                is InstallResult.NeedsSpace -> return PackInstallResult.NeedsSpace(result.needBytes, result.freeBytes)
                is InstallResult.Failed -> return PackInstallResult.Failed(result.code, result.message)
                InstallResult.Cancelled -> return PackInstallResult.Cancelled
            }
        }
        val installed = installedResult(pack)
        onProgress(PackState.Installed(pack.id, installed.bytes))
        installed
    }

    fun cancel(pack: ModelPack) {
        pack.artifacts.forEach { store.cancel(it.deliverable.id) }
    }

    /** Acquire every constituent file, or release what was acquired and return null. */
    fun lease(pack: ModelPack): ModelPackLease? {
        val acquired = mutableListOf<DeliverableLease>()
        val files = linkedMapOf<String, File>()
        for (artifact in pack.artifacts) {
            val lease = store.lease(artifact.deliverable.id)
            if (lease == null) {
                acquired.forEach { it.close() }
                return null
            }
            acquired += lease
            files[artifact.name] = File(lease.path)
        }
        val closed = AtomicBoolean(false)
        return ModelPackLease(pack, files.toMap()) {
            if (closed.compareAndSet(false, true)) acquired.forEach { it.close() }
        }
    }

    /**
     * Delete every file only after confirming none is leased. A partially deleted pack is worse than
     * a refused one, so the whole pack is refused when any constituent is in use.
     */
    fun delete(pack: ModelPack): Boolean {
        val installed = pack.artifacts.filter { store.state(it.deliverable.id) is DownloadState.Installed }
        if (installed.any { store.isLeased(it.deliverable.id) }) return false
        return installed.all { store.delete(it.deliverable.id) }
    }

    suspend fun verify(pack: ModelPack): PackState {
        pack.artifacts.forEach { store.verify(it.deliverable.id) }
        return state(pack)
    }

    fun usage(): StorageUsage = store.usage()

    private fun installedResult(pack: ModelPack): PackInstallResult.Installed {
        val sha = pack.artifacts.mapNotNull { artifact ->
            (store.state(artifact.deliverable.id) as? DownloadState.Installed)?.let { artifact.name to it.sha256 }
        }.toMap()
        return PackInstallResult.Installed(pack.id, sha, pack.downloadBytes)
    }

    private fun progress(
        pack: ModelPack,
        artifactId: String,
        index: Int,
        count: Int,
        state: DownloadState
    ): PackState = when (state) {
        is DownloadState.Downloading -> PackState.Downloading(
            pack.id, artifactId, index + 1, count, state.bytes, state.totalBytes, state.bytesPerSecond, state.resumable
        )
        DownloadState.Verifying -> PackState.Verifying
        else -> state(pack)
    }

    private fun fitReason(pack: ModelPack, budget: FitBudget): String? {
        val needed = pack.residentBytes + budget.overheadBytes
        return if (needed <= budget.availableBytes) null else {
            "${pack.displayName} needs about ${needed / 1_000_000} MB of memory; " +
                "this device offers ${budget.availableBytes / 1_000_000} MB."
        }
    }

    private companion object {
        const val SLACK_BYTES = 64L * 1024 * 1024
    }
}
