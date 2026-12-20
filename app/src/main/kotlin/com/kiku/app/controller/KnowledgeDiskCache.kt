// SAF providers throw platform exceptions that must become a named status instead of a crash.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import android.net.Uri
import com.kiku.pipeline.retrieval.IndexReport
import com.kiku.pipeline.retrieval.KnowledgeDocument
import com.kiku.pipeline.retrieval.KnowledgeIndexStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * The reader's knowledge base over SAF (ADR-0009), with a persistent incremental cache.
 *
 * Only explicitly linked folders may be read. Retrieval itself stays local unless the reader chose a LAN
 * embedder; a separate, consent-gated assistant may use matching excerpts. The embedder is on-device or the
 * reader's own local server. Retrieval remains BM25-only when no embedder is installed or fits beside the live
 * models. The cache is written after every successful pass and restored before the next one, so unchanged files
 * are not embedded twice.
 *
 * Builds share a mutex. Closing invalidates queued work, and [KnowledgeIndex] defers native destruction
 * until an in-flight search returns.
 */
internal class KnowledgeDiskCache(
    private val env: AppEnvironment,
    private val texts: TextRuntimes
) : AutoCloseable {

    private val cache = FileKnowledgeCacheStore(File(env.context.filesDir, "knowledge/index-cache.bin"))
    private val index = KnowledgeIndex(cache)
    val voyage = MeetingVoyage(env)
    private val mutex = Mutex()
    private val generation = AtomicLong()
    private var indexing: Job? = null

    @Volatile
    private var indexedFolder: String? = null

    init {
        // Runs between stages, never during retrieval. Keep the disk cache and queued folder work.
        env.releaseKnowledge = {
            index.close()
            indexedFolder = null
        }
    }

    @Volatile
    private var status: String = initialStatus()

    fun currentStatus(): String = status

    @Synchronized
    fun chooseFolder(uri: Uri) {
        if (!env.snapshot.value.aiEnabled) return
        val remembered = runCatching { env.documents.rememberRead(uri) }.isSuccess
        if (!remembered) {
            publish("That folder did not grant permanent access; knowledge search is unchanged")
            env.update { it.copy(error = "The selected provider did not grant persistent folder access") }
            return
        }
        invalidate()
        voyage.clear()
        env.preferences.edit().putString(KEY, uri.toString()).apply()
        voyage.index.changed()
        launchIndex()
    }

    @Synchronized fun refresh() {
        if (!env.snapshot.value.aiEnabled || RuntimeBudget.anyCaptureActive(env)) return
        invalidate()
        launchIndex()
    }

    private fun launchIndex() {
        val run = generation.get()
        publish("Reading the knowledge folder…")
        indexing = env.work("knowledge-index") {
            env.withModelStage(ModelStage.INDEX) {
                mutex.withLock { runIndexLocked(run, live = false) }
            }
        }
    }

    /** Index once per linked folder; a later call is a no-op. Returns false when there is nothing to search. */
    suspend fun ensureIndexed(live: Boolean, sessionId: String? = null): Boolean {
        val run = synchronized(this) { generation.get() }
        if (!active(run)) return false
        val folder = env.preferences.getString(KEY, null)
        if (folder == null) {
            publish("No knowledge folder selected")
            return false
        }
        if (indexedFolder == folder) return true
        return mutex.withLock {
            if (!active(run)) return false
            if (indexedFolder == folder) return true
            runIndexLocked(run, live, sessionId) != null
        }
    }

    /** Stop a live recording from inheriting the previous embedding model's resident memory. */
    fun beginSession() { voyage.clear(); invalidate() }

    fun endSession() { voyage.clear(); invalidate() }

    @Synchronized
    private fun invalidate() {
        generation.incrementAndGet()
        indexing?.cancel()
        indexing = null
        index.close()
        indexedFolder = null
    }

    fun retriever(sessionId: String?, live: Boolean = false): KnowledgeRetriever =
        KnowledgeRetriever.scored { query, localTerms, limit, minScore ->
            val run = synchronized(this) { generation.get() }
            if (!active(run)) return@scored emptyList()
            if (!ensureIndexed(live || RuntimeBudget.anyCaptureActive(env), sessionId) || !active(run)) {
                return@scored emptyList()
            }
            val hits = index.search(query, if (limit > 0) limit else 5, minScore,
                sessionId ?: KNOWLEDGE_SESSION, localTerms)
            if (active(run)) hits else emptyList()
        }

    override fun close() = endSession()

    private fun active(run: Long): Boolean = run == generation.get() && env.snapshot.value.aiEnabled

    private fun checkActive(run: Long) {
        if (!active(run)) throw CancellationException("Knowledge indexing stopped")
    }

    private suspend fun runIndexLocked(run: Long, live: Boolean, sessionId: String? = null): IndexReport? {
        return try {
            rebuild(run, live, sessionId)
        } catch (cancelled: CancellationException) {
            // A folder switch invalidates just this lookup, not the live worker asking the question.
            currentCoroutineContext().ensureActive()
            if (active(run)) throw cancelled
            null
        } catch (error: Exception) {
            if (active(run)) publish("Could not index the knowledge folder. Check access (${error::class.simpleName}).")
            null
        }
    }

    private suspend fun rebuild(run: Long, live: Boolean, sessionId: String?): IndexReport? {
        if (!active(run)) return null
        val folder = env.preferences.getString(KEY, null)
        if (folder == null) {
            publish("No knowledge folder selected")
            return null
        }
        val documents = env.documents.readKnowledge(Uri.parse(folder)) { count ->
            checkActive(run)
            publish("Reading $count knowledge files…")
        }
        if (!active(run)) return null
        val embeddingSession = sessionId ?: if (live) env.snapshot.value.liveSessionId else null
        val liveNow = live || RuntimeBudget.anyCaptureActive(env)
        val snapshot = if (liveNow) cache.load() else null
        val id = env.selectedPack(com.kiku.core.SlotName.EMBEDDING)?.artifacts?.singleOrNull()?.deliverable?.id
        val ready = id != null && snapshot?.any { it.embeddingModelId == id } == true
        val plan = texts.embeddingPlan(embeddingSession ?: KNOWLEDGE_SESSION, liveNow, ready)
        val report = try {
            checkActive(run)
            val cachedOnly = liveNow && plan.embedder !is GatewayTextEmbedder
            index.rebuild(documents.map { KnowledgeDocument(it.key, it.value) }, plan.embedder,
                cachedOnly = cachedOnly, snapshot = snapshot) { state ->
                checkActive(run)
                publish(progress(state))
            }
        } catch (error: Exception) {
            runCatching { plan.embedder?.close() }
            throw error
        }
        synchronized(this) {
            if (!active(run)) return null
            indexedFolder = folder
            publish(summary(report, plan.reason))
        }
        return report
    }

    private fun summary(report: IndexReport, embedderReason: String?): String = buildString {
        append("Indexed ${report.chunkCount} chunks from ${report.fileCount} files")
        if (report.embeddedChunkCount > 0) append(" · ${report.embeddedChunkCount} embedded")
        if (report.reusedFileCount > 0) append(" · ${report.reusedFileCount} reused from cache")
        if (embedderReason != null) append(" · BM25-only: $embedderReason")
        report.degradedReason?.let { append(" · dense retrieval degraded: $it") }
    }

    private fun progress(state: KnowledgeIndexStatus): String = when (state) {
        KnowledgeIndexStatus.Idle -> "Preparing the knowledge index…"
        KnowledgeIndexStatus.Scanning -> "Reading knowledge files…"
        is KnowledgeIndexStatus.Embedding -> state.activeRange?.let { range ->
            "Embedding chunks ${range.first}–${range.last} of ${state.total}"
        } ?: "Embedding ${state.completed} of ${state.total} chunks"
        is KnowledgeIndexStatus.Completed ->
            "Indexed ${state.chunkCount} chunks (${state.denseChunkCount} embedded)"
    }

    private fun publish(message: String) {
        if (!env.snapshot.value.aiEnabled) return
        status = message
        env.update { if (it.aiEnabled) it.copy(kbStatus = message) else it }
    }

    private fun initialStatus(): String =
        if (env.preferences.getString(KEY, null) == null) {
            "No knowledge folder selected"
        } else {
            "Knowledge folder linked; indexing starts when a meeting or question needs it"
        }

    private companion object {
        const val KEY = KNOWLEDGE_FOLDER
        const val KNOWLEDGE_SESSION = "knowledge-index"
    }
}
