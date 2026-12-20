package com.kiku.app.specialists

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal data class BundleState(
    val installed: Boolean = false,
    val percent: Int? = null,
    val message: String? = null,
)

/** One app-private pack. Only explicit document selection can start IO. No model hub or network access. */
internal class SpecialistStore(context: Context) {
    private val app = context.applicationContext
    private val preferences get() = app.getSharedPreferences("specialist-notes", Context.MODE_PRIVATE)
    private val bundle: VerifiedBundle get() = checkNotNull(current)
    val state = status.asStateFlow()

    init {
        synchronized(status) {
            if (current == null) {
                current = VerifiedBundle(File(app.noBackupFilesDir, "specialists-1"), pins)
                worker.launch { mutex.withLock { status.value = BundleState(installed = bundle.ready()) } }
            }
        }
    }

    suspend fun requireFile(id: String): File = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val context = currentCoroutineContext()
                bundle.requireFile(id) { context.ensureActive() }
            } finally {
                if (!bundle.ready()) status.value = BundleState()
            }
        }
    }

    var useAttune: Boolean
        get() = preferences.getBoolean("attune", true)
        set(value) {
            preferences.edit().putBoolean("chat-attune", attuneForChat).putBoolean("attune", value).apply()
        }

    /** A legacy explicit setting applied to both roles. Freeze it before editing notes alone. */
    var attuneForChat: Boolean
        get() = com.kiku.app.controller.attuneChatChoice(option("chat-attune"), option("attune"))
        set(value) = preferences.edit().putBoolean("chat-attune", value).apply()

    private fun option(key: String) = preferences.getBoolean(key, false).takeIf { preferences.contains(key) }

    fun chatSelected(): Boolean = attuneForChat && bundle.ready()

    /** For local notes only; never bypass an explicitly selected external provider. */
    fun attuneSelected(): Boolean = bundle.ready() && useAttune

    fun importBundle(uri: Uri) {
        synchronized(status) {
            if (job?.isActive == true) return
            status.value = BundleState(percent = 0)
            val started = worker.launch { mutex.withLock { install(uri) } }
            job = started
            started.invokeOnCompletion { cause ->
                synchronized(status) {
                    if (job === started && cause is CancellationException && status.value.percent != null) {
                        status.value = BundleState(message = "Import cancelled")
                    }
                }
            }
        }
    }

    fun cancelImport() { job?.cancel() }

    private suspend fun install(uri: Uri) {
        try {
            val context = currentCoroutineContext()
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("No local input")
            input.use {
                bundle.install(it) { written ->
                    context.ensureActive()
                    val percent = (written * 100 / bundle.size).toInt()
                    if (status.value.percent != percent) status.value = BundleState(percent = percent)
                }
            }
            status.value = BundleState(installed = true)
        } catch (cancelled: CancellationException) {
            status.value = BundleState(installed = bundle.ready(), message = "Import cancelled")
            throw cancelled
        } catch (_: IOException) {
            status.value = BundleState(message = "Check the original Kiku ZIP and 7.5 GB free space, then retry.")
        } catch (_: SecurityException) {
            status.value = BundleState(message = "Can’t read this file. Choose a local copy of the Kiku ZIP.")
        }
    }

    private companion object {
        val mutex = Mutex()
        val status = MutableStateFlow(BundleState())
        val worker = CoroutineScope(
            Dispatchers.IO.limitedParallelism(1) + SupervisorJob() + CoroutineName("kiku-bundle")
        )
        @Volatile var current: VerifiedBundle? = null
        @Volatile var job: Job? = null

        // Pinned bundle order, measured sizes, licences, revisions and hashes: catalogue/specialists.json.
        val pins = listOf(
            SpecialistPin("spokenly", 639442784L,
                "66509e0fe1578d2ac4b0773c79a6c83e8d6f218618dfe11e4532beacd999b6e8"),
            SpecialistPin("horizon", 268432863L,
                "a732af171c17413f709d2a37550353cb92d0f07412fc5b7ed0cf7e34efa1ec57"),
            SpecialistPin("tokenizer", 34363286L,
                "f34b44a6dc8a0eef651bfa10e8325057530152606a69d9c3b6ae02efb1558f0a"),
            SpecialistPin("qwen35", 1280835840L,
                "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223"),
            SpecialistPin("lectio", 43660288L,
                "04fe02bf1885b405e403a3e81df2deac786d894c394939ccee679f57c0e7da7e"),
            SpecialistPin("attune", 5163127712L,
                "d06f71d473860d681ae237ddf94fc0ea1985a4e67443746e81019dcd97f9ff5e"),
        )
    }
}
