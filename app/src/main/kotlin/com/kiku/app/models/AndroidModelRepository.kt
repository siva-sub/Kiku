package com.kiku.app.models

import android.app.ActivityManager
import android.content.Context
import com.kiku.core.FitBudget
import com.kiku.core.SlotName
import com.kiku.pipeline.model.DeliverableStore
import com.kiku.pipeline.model.FailureCode
import com.kiku.pipeline.model.FileSystemDeliverableStore
import com.kiku.pipeline.model.HttpFetcher
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.PackInstallResult
import com.kiku.pipeline.model.PackInstaller
import com.kiku.pipeline.model.PackState
import com.kiku.pipeline.model.StorageUsage
import com.kiku.pipeline.model.VoxNexusDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** One row of the model manager, projected for the UI and for the controller's install actions. */
data class ModelPackRow(
    val pack: ModelPack,
    val state: PackState,
    val installed: Boolean,
    val progress: Double?,
    val fitReason: String?,
    val defaultForSlot: Boolean,
    val residentBasis: String
)

/**
 * The app-facing catalogue and install surface. It owns the repository layout, the fit budget from
 * the device's real total RAM, and the single [PackInstaller]; [FileSystemDeliverableStore] remains
 * the only byte writer (ADR-0024).
 *
 * Methods return immediately and publish through [rows]/[usage]; the `*Now` variants are for the
 * controller's integration tests and suspend until the same operation has finished.
 */
class AndroidModelRepository(context: Context) : Closeable {

    private val entries = if (OfflineSpeech.bundled) {
        OfflineSpeech.packs(com.kiku.app.BuildConfig.OFFLINE_EDITION == "full")
    } else KikuCatalogue.packs
    private val byId = entries.map { it.pack }.associateBy { it.id }
    private val budget = FitBudget(totalMemBytes = totalMemoryBytes(context.applicationContext))
    private val store: DeliverableStore = FileSystemDeliverableStore(
        root = File(context.applicationContext.filesDir, "models"),
        fetcher = if (OfflineSpeech.bundled) {
            val assets = context.applicationContext.assets
            val pins = byId.values.flatMap { it.artifacts }.map { it.deliverable }
            BundledFetcher(pins) { assets.open(it, android.content.res.AssetManager.ACCESS_STREAMING) }
        } else HttpFetcher()
    )
    private val installer = PackInstaller(store)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operations = Mutex()

    private val _rows = MutableStateFlow(initialRows())
    val rows: StateFlow<List<ModelPackRow>> = _rows.asStateFlow()

    private val _usage = MutableStateFlow(store.usage())
    val usage: StateFlow<StorageUsage> = _usage.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val issuedLeases = CopyOnWriteArrayList<ModelPackLease>()

    init {
        // One IO worker, in priority order. Restart resumes partial files, never re-copies a ready pack.
        if (OfflineSpeech.bundled) scope.launch {
            for (pack in byId.values) {
                prepareBundled(pack)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // A damaged APK or local store must not prevent other packs starting.
    private suspend fun prepareBundled(pack: ModelPack) {
        try {
            if (installer.state(pack) !is PackState.Installed) installNow(pack.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            publish(pack, PackState.Failed(FailureCode.UNKNOWN, error.message ?: "Cannot unpack this model", true))
        }
    }

    fun packs(): List<ModelPack> = byId.values.toList()

    fun defaultPack(slot: SlotName): ModelPack? =
        entries.firstOrNull { it.defaultForSlot && it.pack.slot == slot }?.pack

    @Suppress("TooGenericExceptionCaught") // An unexpected store failure is a named row state, not a crash.
    fun install(packId: String, readToken: String? = null) {
        val pack = requirePack(packId)
        require(readToken == null || pack.id == VoxNexusDownload.PACK_ID) { "Unexpected model credential" }
        if (jobs[packId]?.isActive == true) return
        jobs[packId] = scope.launch {
            try {
                operations.withLock { installLocked(pack, readToken) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: RuntimeException) {
                val message = if (readToken == null) error.message else null
                publish(pack, PackState.Failed(FailureCode.UNKNOWN, message ?: "install failed", true))
            } finally {
                jobs.remove(packId)
                refresh()
            }
        }
    }

    fun cancel(packId: String) {
        jobs[packId]?.cancel()
        // The gated fetcher observes job cancellation. Cancelling every pending file would pre-cancel
        // those files on the next attempt and require a fresh token for each of them.
        if (packId != VoxNexusDownload.PACK_ID) byId[packId]?.let(installer::cancel)
    }

    @Suppress("TooGenericExceptionCaught")
    fun verify(packId: String) {
        val pack = requirePack(packId)
        if (jobs[packId]?.isActive == true) return
        jobs[packId] = scope.launch {
            try {
                operations.withLock {
                    publish(pack, PackState.Verifying)
                    publish(pack, installer.verify(pack))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: RuntimeException) {
                publish(pack, PackState.Failed(FailureCode.UNKNOWN, error.message ?: "verify failed", true))
            } finally {
                jobs.remove(packId)
                refresh()
            }
        }
    }

    fun delete(packId: String) {
        val pack = requirePack(packId)
        if (jobs[packId]?.isActive == true) return
        jobs[packId] = scope.launch {
            try {
                operations.withLock {
                    installer.delete(pack)
                    publish(pack, installer.state(pack))
                }
            } finally {
                jobs.remove(packId)
                refresh()
            }
        }
    }

    suspend fun installNow(packId: String): PackInstallResult = operations.withLock {
        val pack = requirePack(packId)
        try {
            installLocked(pack)
        } finally {
            refresh()
        }
    }

    suspend fun verifyNow(packId: String): PackState = operations.withLock {
        val pack = requirePack(packId)
        try {
            publish(pack, PackState.Verifying)
            installer.verify(pack).also { publish(pack, it) }
        } finally {
            refresh()
        }
    }

    suspend fun deleteNow(packId: String): Boolean = operations.withLock {
        val pack = requirePack(packId)
        try {
            val deleted = installer.delete(pack)
            publish(pack, installer.state(pack))
            deleted
        } finally {
            refresh()
        }
    }

    /** Every constituent file is leased, or nothing is. The caller must close the lease. */
    fun lease(packId: String): ModelPackLease? {
        val pack = requirePack(packId)
        return installer.lease(pack)?.also(issuedLeases::add)
    }

    fun leaseForSlot(slot: SlotName): ModelPackLease? = defaultPack(slot)?.let { lease(it.id) }

    fun refresh() {
        _rows.value = entries.map { catalogue ->
            val pack = catalogue.pack
            ModelPackRow(
                pack = pack,
                state = installer.state(pack),
                installed = installer.state(pack) is PackState.Installed,
                progress = null,
                fitReason = fitReason(pack),
                defaultForSlot = catalogue.defaultForSlot,
                residentBasis = catalogue.residentBasis
            )
        }
        _usage.value = store.usage()
    }

    override fun close() {
        jobs.values.forEach { it.cancel() }
        jobs.keys.forEach { id -> byId[id]?.let(installer::cancel) }
        scope.cancel()
        issuedLeases.forEach { runCatching { it.close() } }
        issuedLeases.clear()
    }

    private suspend fun installLocked(pack: ModelPack, readToken: String? = null): PackInstallResult {
        suspend fun download() = installer.install(pack, budget) { state -> publish(pack, state) }
        val result = when {
            OfflineSpeech.bundled || pack.id != VoxNexusDownload.PACK_ID -> download()
            readToken == null || !VoxNexusDownload.validToken(readToken) -> PackInstallResult.Failed(
                FailureCode.HTTP_ERROR, "Open Settings → Models → Live speech to authorize VoxNexus"
            )
            else -> VoxNexusDownload.withReadToken(pack, readToken) { download() }
        }
        when (result) {
            is PackInstallResult.Installed -> publish(pack, PackState.Installed(pack.id, result.bytes))
            is PackInstallResult.DoesNotFit -> publish(
                pack, PackState.Failed(FailureCode.DOES_NOT_FIT, result.reason, false)
            )
            is PackInstallResult.NeedsSpace -> publish(
                pack, PackState.Failed(FailureCode.OUT_OF_SPACE, "needs ${result.needBytes} bytes", true)
            )
            is PackInstallResult.Failed -> publish(pack, PackState.Failed(result.code, result.message, true))
            PackInstallResult.Cancelled -> publish(pack, PackState.Cancelled)
        }
        return result
    }

    private fun publish(pack: ModelPack, state: PackState) {
        val progress = (state as? PackState.Downloading)?.let {
            if (it.totalBytes <= 0) 0.0 else (it.bytes.toDouble() / it.totalBytes).coerceIn(0.0, 1.0)
        }
        _rows.value = _rows.value.map { row ->
            if (row.pack.id != pack.id) row else row.copy(
                state = state,
                installed = state is PackState.Installed,
                progress = progress
            )
        }
    }

    private fun initialRows(): List<ModelPackRow> = entries.map { catalogue ->
        val pack = catalogue.pack
        val state = installer.state(pack)
        ModelPackRow(
            pack = pack,
            state = state,
            installed = state is PackState.Installed,
            progress = null,
            fitReason = fitReason(pack),
            defaultForSlot = catalogue.defaultForSlot,
            residentBasis = catalogue.residentBasis
        )
    }

    private fun fitReason(pack: ModelPack): String? {
        val needed = pack.residentBytes + budget.overheadBytes
        return if (needed <= budget.availableBytes) null else {
            "${pack.displayName} needs about ${needed / 1_000_000} MB of memory; " +
                "this device offers ${budget.availableBytes / 1_000_000} MB."
        }
    }

    private fun requirePack(packId: String): ModelPack =
        byId[packId] ?: throw IllegalArgumentException("unknown pack: $packId")

    private fun totalMemoryBytes(context: Context): Long = ActivityManager.MemoryInfo().apply {
        requireNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(this)
    }.totalMem.coerceAtLeast(1L)
}
