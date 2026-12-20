package com.kiku.app.controller

import com.kiku.core.SessionPhase
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.gateway.SearchHit
import com.kiku.pipeline.gateway.SearchProvider
import com.kiku.pipeline.query.Retriever
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** No saved preference. A later meeting, role change, or stop cannot inherit this grant. */
internal class MeetingSearch(
    private val env: AppEnvironment, private val audit: (String) -> Unit,
    private val clock: () -> Long = android.os.SystemClock::elapsedRealtime
) {
    private var lastQueryAt: Long? = null
    private var owner: String? = null
    private var count = 0

    @Synchronized fun refresh(granted: Boolean = false) {
        val selected = env.gateway.searchProvider()
        val session = env.snapshot.value.liveSessionId
        val active = selected != null && session != null && env.gateway.searchGranted(session, selected)
        env.update { state ->
            val retain = granted || state.searchEnabled && state.searchAvailable == selected
            state.copy(searchAvailable = selected, searchEnabled = active && retain && state.liveSessionId == session)
        }
    }

    @Synchronized
    fun set(id: String, provider: SearchProvider?) {
        if (env.snapshot.value.liveSessionId != id) return
        if (provider == null) {
            env.gateway.revokeSearch(id)
        } else {
            if (!env.snapshot.value.canSearch(id) || env.gateway.searchProvider() != provider) return
            try {
                env.gateway.grantSearch(id, provider)
            } catch (_: ProviderFailureException) {
                refresh()
                return
            }
        }
        refresh(granted = provider != null)
        env.update { if (it.liveSessionId == id) it.copy(searchStatus = null) else it }
    }

    fun augment(id: String, base: Retriever, automatic: Boolean): Retriever =
        WebEvidence(base) { terms -> find(id, terms, automatic) }

    private suspend fun find(id: String, terms: String, automatic: Boolean): List<SearchHit> {
        val state = env.snapshot.value
        val provider = state.searchAvailable ?: return emptyList()
        if (!state.searchEnabled || !state.canSearch(id)) return emptyList()
        if (!env.gateway.searchGranted(id, provider) || !admit(id, automatic)) return emptyList()
        status(id, "Searching the web…")
        return try {
            val hits = env.gateway.search(id, provider, terms)
            currentCoroutineContext().ensureActive()
            if (!env.snapshot.value.canSearch(id) || !env.gateway.searchGranted(id, provider)) return emptyList()
            status(id, if (hits.isEmpty()) "No web results" else "Web sources: ${hits.size}")
            hits
        } catch (_: ProviderFailureException) {
            status(id, "Search unavailable · using meeting sources")
            emptyList()
        } finally {
            audit(id)
        }
    }

    @Synchronized private fun admit(id: String, automatic: Boolean): Boolean {
        if (owner != id) {
            owner = id
            lastQueryAt = null
            count = 0
        }
        val now = clock()
        if (count >= 12) {
            status(id, "Meeting search limit reached")
            return false
        }
        if (automatic && lastQueryAt?.let { now - it < 15_000L } == true) return false
        lastQueryAt = now
        count++
        return true
    }

    private fun status(id: String, message: String) = env.update {
        if (it.canSearch(id) && it.searchEnabled) it.copy(searchStatus = message) else it
    }
}

internal fun AppSnapshot.canSearch(id: String): Boolean =
    id == liveSessionId && phase == SessionPhase.RECORDING && !importingAudio &&
        aiEnabled && !speechQueued && !paused && !muted
