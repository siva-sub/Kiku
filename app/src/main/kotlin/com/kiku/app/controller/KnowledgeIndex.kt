package com.kiku.app.controller

import com.kiku.pipeline.retrieval.IndexReport
import com.kiku.pipeline.retrieval.KnowledgeBase
import com.kiku.pipeline.retrieval.KnowledgeDocument
import com.kiku.pipeline.retrieval.KnowledgeIndexStatus
import com.kiku.pipeline.retrieval.SearchHit
import com.kiku.pipeline.retrieval.TextEmbedder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The in-process index owner (ADR-0009): a [KnowledgeBase] whose cache survives restarts through a
 * [KnowledgeCacheStore], plus one embedder at a time.
 *
 * A rebuild creates a fresh [KnowledgeBase] and swaps it in only after the whole pass succeeds, so a failed
 * re-index leaves the previous searchable index intact. The mutex serialises rebuild and search: an embedding
 * call is bounded work, and letting a search race a cache swap is how a half-built index becomes visible.
 * [close] and [rebuild] also count in-flight work: a native embedder is destroyed only after the search or
 * rebuild using it returns, never underneath it.
 */
internal class KnowledgeIndex(private val cache: KnowledgeCacheStore) : AutoCloseable {

    private val mutex = Mutex()
    private val state = Any()
    private var base: KnowledgeBase = KnowledgeBase(null)
    private var embedder: TextEmbedder? = null
    private var active = 0
    private var closed = false

    suspend fun rebuild(
        documents: List<KnowledgeDocument>,
        newEmbedder: TextEmbedder?,
        cachedOnly: Boolean = false,
        snapshot: List<com.kiku.pipeline.retrieval.CachedDocument>? = null,
        onProgress: (KnowledgeIndexStatus) -> Unit = {}
    ): IndexReport = mutex.withLock {
        beginRebuild()
        try {
            val fresh = KnowledgeBase(newEmbedder, cachedOnly = cachedOnly)
            fresh.restoreCache(snapshot ?: cache.load())
            val context = currentCoroutineContext()
            val report = fresh.index(documents) { progress ->
                context.ensureActive()
                synchronized(state) { ensureOpen() }
                onProgress(progress)
            }
            val previous = synchronized(state) {
                ensureOpen()
                embedder.also {
                    embedder = newEmbedder
                    base = fresh
                }
            }
            // A full disk must not fail a retrieval that already succeeded; the next pass simply re-embeds.
            if (!cachedOnly) runCatching { cache.save(fresh.cacheSnapshot()) }
            if (previous != null && previous !== newEmbedder) runCatching { previous.close() }
            report
        } finally {
            endWork()
        }
    }

    suspend fun search(
        query: String,
        limit: Int = 5,
        minScore: Double = 0.0,
        sessionId: String? = null,
        localTerms: String = query
    ): List<SearchHit> =
        mutex.withLock {
            val current = beginSearch() ?: return emptyList()
            try {
                // Keep the audit identity and its embedding call under the same search lock.
                if (sessionId != null) synchronized(state) {
                    (embedder as? SessionAwareTextEmbedder)?.useSession(sessionId)
                }
                // Check the actual index under the lock, not a potentially stale provider setting.
                val local = embedder == null || embedder is ReservedTextEmbedder
                val results = current.search(if (local) localTerms else query, limit, minScore)
                synchronized(state) { if (closed) emptyList() else results }
            } finally {
                endWork()
            }
        }

    /** The narrow adapter the query engine uses. */
    fun retriever(): KnowledgeRetriever = KnowledgeRetriever.scored { query, localTerms, limit, minScore ->
        search(query, if (limit > 0) limit else 5, minScore, localTerms = localTerms)
    }

    /** Retire the embedder; an in-flight search keeps it alive until its embedding call returns. */
    override fun close() {
        val retired = synchronized(state) {
            closed = true
            if (active == 0) detachLocked() else null
        }
        retired?.let(::closeDetached)
    }

    private fun ensureOpen() {
        if (closed) throw CancellationException("The knowledge index was released during a rebuild")
    }

    private fun beginRebuild() {
        synchronized(state) {
            closed = false
            active++
        }
    }

    private fun beginSearch(): KnowledgeBase? = synchronized(state) {
        if (closed) return null
        active++
        base
    }

    private fun endWork() {
        val retired = synchronized(state) {
            active--
            if (active == 0 && closed) detachLocked() else null
        }
        retired?.let(::closeDetached)
    }

    /** Caller holds [state]. Resets the searchable base and returns the embedder that may now be closed. */
    private fun detachLocked(): TextEmbedder? {
        val previous = embedder
        embedder = null
        base = KnowledgeBase(null)
        return previous
    }

    private fun closeDetached(retired: TextEmbedder) {
        runCatching { retired.close() }
    }
}
