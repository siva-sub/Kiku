// A storage or provider error must leave the ordinary on-device index usable.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import android.net.Uri
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.retrieval.KnowledgeBase
import com.kiku.pipeline.retrieval.KnowledgeDocument
import com.kiku.pipeline.retrieval.KnowledgeIndexCache
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One explicit manual pass. Never refresh remote vectors merely because a document changed. */
internal class VoyageIndex(private val env: AppEnvironment) {
    private val diagnostics = DiagnosticEgressLog(File(env.context.filesDir, "provider-diagnostics"))
    private val file = File(env.context.filesDir, "knowledge/voyage-v1.bin")
    private val cache = FileKnowledgeCacheStore(file)
    private var owner: String? = null
    private var indexing: Job? = null

    init {
        val folder = folder()
        env.update { it.copy(knowledgeLinked = folder != null, voyageReady = ready(folder)) }
    }

    fun folder(): String? = env.preferences.getString(KNOWLEDGE_FOLDER, null)

    private fun ready(folder: String?): Boolean = folder != null && file.isFile &&
        env.preferences.getString(INDEXED, null) == KnowledgeIndexCache.hash(folder)

    @Synchronized fun changed() {
        cancel()
        env.snapshot.value.liveSessionId?.let { env.gateway.revokeVoyage(it) }
        env.update { it.copy(knowledgeLinked = true, voyageReady = ready(folder()), voyageActive = false) }
    }

    @Synchronized fun cancel() {
        owner?.let { env.gateway.revokeVoyage(it) }
        owner = null
        indexing?.cancel()
        indexing = null
        env.update { it.copy(voyageIndexing = false, voyageStatus = null) }
    }

    @Synchronized fun prepare(key: String?) {
        if (key == null) return cancel()
        val folder = folder() ?: return
        if (!env.snapshot.value.aiEnabled || RuntimeBudget.anyCaptureActive(env) || owner != null) return
        val id = "knowledge-" + UUID.randomUUID()
        try {
            env.gateway.grantVoyage(id, key, documents = true, rerank = false)
        } catch (_: ProviderFailureException) {
            env.update { it.copy(voyageStatus = "Check your Voyage key") }
            return
        }
        owner = id
        env.update { it.copy(voyageIndexing = true, voyageStatus = "Preparing Voyage vectors…") }
        indexing = env.work("voyage-index") {
            try {
                build(folder, id)
            } catch (stop: CancellationException) {
                throw stop
            } catch (_: Exception) {
                publish(id, "Voyage failed · local search is unchanged")
            } finally {
                env.gateway.revokeVoyage(id)
                synchronized(this@VoyageIndex) {
                    if (owner == id) {
                        owner = null
                        env.update { it.copy(voyageIndexing = false) }
                    }
                }
            }
        }
    }

    private suspend fun build(folder: String, id: String) {
        val docs = env.documents.readKnowledge(Uri.parse(folder)) { checkActive(id, folder) }
        val model = VoyageVectors(true) { inputs ->
            currentCoroutineContext().ensureActive()
            checkActive(id, folder)
            try {
                env.gateway.voyageEmbed(id, inputs, documents = true)
            } catch (_: ProviderFailureException) {
                // Do not keep billing for later batches after the first failed request.
                env.gateway.revokeVoyage(id)
                error("Voyage index failed")
            } finally {
                env.gateway.auditRecordsFor(id).forEach(diagnostics::append)
            }
        }
        val kb = KnowledgeBase(model, embeddingBatchSize = 4)
        if (ready(folder)) kb.restoreCache(cache.load())
        val report = kb.index(docs.map { KnowledgeDocument(it.key, it.value) }) { checkActive(id, folder) }
        currentCoroutineContext().ensureActive()
        check(report.embeddedChunkCount == report.chunkCount)
        synchronized(this) {
            checkActive(id, folder)
            // Invalidate the marker before replacing the payload, even across a process restart.
            check(env.preferences.edit().remove(INDEXED).commit())
            cache.save(kb.cacheSnapshot())
            val valid = report.chunkCount > 0
            if (valid) env.preferences.edit().putString(INDEXED, KnowledgeIndexCache.hash(folder)).apply()
            env.update { it.copy(voyageReady = valid, voyageStatus = "Voyage · ${report.chunkCount} chunks indexed") }
        }
    }

    @Synchronized private fun publish(id: String, text: String) {
        if (owner == id) env.update { it.copy(voyageReady = ready(folder()), voyageStatus = text) }
    }

    @Synchronized private fun checkActive(id: String, target: String) {
        val selected = owner == id && folder() == target
        if (!selected || !env.snapshot.value.aiEnabled || RuntimeBudget.anyCaptureActive(env)) {
            throw CancellationException("Index approval expired")
        }
    }

    /** Check current files against the saved hashes. The live adapter cannot send missing documents. */
    suspend fun open(id: String, permitted: () -> Boolean): KnowledgeBase? {
        val folder = folder() ?: return null
        if (!ready(folder) || !permitted()) return null
        val docs = env.documents.readKnowledge(Uri.parse(folder)) { check(permitted()) }
        val model = VoyageVectors(false) { inputs ->
            check(permitted() && folder() == folder)
            env.gateway.voyageEmbed(id, inputs, documents = false)
        }
        val kb = KnowledgeBase(model, cachedOnly = true)
        kb.restoreCache(cache.load())
        val report = kb.index(docs.map { KnowledgeDocument(it.key, it.value) })
        return kb.takeIf { report.embeddedChunkCount > 0 && permitted() && folder() == folder }
    }

    private companion object {
        const val INDEXED = "voyage-indexed-v1"
    }
}

internal const val KNOWLEDGE_FOLDER = "knowledge-folder"
