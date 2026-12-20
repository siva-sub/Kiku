// Storage and provider failures must fall back to the local knowledge folder.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.retrieval.KnowledgeBase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Held by the live coordinator. A permit belongs to one session, one folder and one approval. */
internal class MeetingVoyage(private val env: AppEnvironment) {
    val index = VoyageIndex(env)
    private val lock = Mutex()
    private class Permit(val id: String, val rerank: Boolean, val query: Boolean) {
        var corpus: KnowledgeBase? = null
    }
    @Volatile private var permit: Permit? = null
    private var countedSession: String? = null
    private var remaining = 12

    @Synchronized fun clear() {
        index.cancel()
        permit?.let { env.gateway.revokeVoyage(it.id) }
        permit = null
        env.update { it.copy(voyageActive = false, voyageStatus = null) }
    }

    @Synchronized fun set(id: String, key: String?, rerank: Boolean) {
        val state = env.snapshot.value
        if (state.liveSessionId != id) return
        if (key == null) return clear()
        if (!state.canSearch(id) || !state.knowledgeLinked) return
        if (!state.voyageReady && !rerank) return
        try {
            env.gateway.grantVoyage(id, key, documents = false, rerank = rerank)
        } catch (_: ProviderFailureException) {
            env.update { it.copy(voyageStatus = "Check your Voyage key") }
            return
        }
        permit = Permit(id, rerank, state.voyageReady)
        env.update { it.copy(voyageActive = true, voyageStatus = null) }
        if (!stateMatches(id)) clear()
    }

    private fun stateMatches(id: String) = env.snapshot.value.let {
        it.canSearch(id) && it.voyageActive && env.gateway.voyageGranted(id, false)
    }

    private fun allowed(p: Permit) = permit === p && stateMatches(p.id)

    @Synchronized private fun admit(p: Permit): Boolean {
        if (!allowed(p)) return false
        // Re-approving or pausing and re-enabling AI must not replenish the meeting allowance.
        if (p.id != countedSession) {
            countedSession = p.id
            remaining = 12
        }
        if (remaining == 0) {
            status(p, "Voyage limit reached · using local search")
            return false
        }
        remaining--
        return true
    }

    private fun status(p: Permit, text: String) {
        env.update {
            if (permit === p && it.liveSessionId == p.id && it.voyageActive) it.copy(voyageStatus = text) else it
        }
    }

    /** Supply the exact visible turn. Fallback topics, generated terms and saved questions stay local. */
    fun augment(id: String, original: String?, base: Retriever, topic: String = "", previous: String = ""): Retriever {
        val p = permit?.takeIf { it.id == id && allowed(it) } ?: return base
        if (original.isNullOrBlank() || original.length > 1024) return base
        return object : Retriever {
            override suspend fun retrieve(query: String, limit: Int, minScore: Double): List<Evidence> = lock.withLock {
                if (query != original || !admit(p)) return@withLock base.retrieve(query, limit, minScore)
                try {
                    val source = remote(p, topic, previous) ?: base
                    val sorted = if (!p.rerank) source else OptionalRerank(source) { q, excerpts ->
                        if (allowed(p)) env.gateway.voyageRerank(id, q, excerpts) else null
                    }
                    val hits = sorted.retrieve(query, limit, minScore)
                    if (allowed(p)) hits else emptyList()
                } catch (stop: CancellationException) {
                    throw stop
                } catch (_: Exception) {
                    status(p, "Voyage unavailable · using local search")
                    if (allowed(p)) base.retrieve(query, limit, minScore) else emptyList()
                }
            }
        }
    }

    private suspend fun remote(p: Permit, topic: String, previous: String): Retriever? {
        if (!p.query) return null
        val kb = p.corpus ?: index.open(p.id) { allowed(p) }?.also { p.corpus = it }
        if (kb == null) {
            status(p, "Refresh Voyage vectors after the meeting")
            return null
        }
        val candidates = KnowledgeRetriever.scored { query, _, limit, minScore ->
            check(allowed(p))
            val hits = kb.search(query, limit, minScore)
            if (kb.degradedReason != null) status(p, "Voyage unavailable · using keyword search")
            hits
        }
        return if (topic.isBlank() && previous.isBlank()) candidates else ContextRetrieval(candidates, topic, previous)
    }
}
