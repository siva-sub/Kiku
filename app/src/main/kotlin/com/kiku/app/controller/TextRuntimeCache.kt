package com.kiku.app.controller

import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One opened text runtime plus the cleanup its cache entry performs when the generator actually closes. */
internal class OpenedTextRuntime(
    val generator: TextGenerator,
    val onClosed: () -> Unit = {}
)

/**
 * The resident suggestions generator and the one-text-model rule (ADR-0008/0010).
 *
 * A generator is reused for the same session and [TextRuntimeKey]; a changed session, pack, provider, endpoint
 * or model retires it. Retirement is deferred until an in-flight native call returns, so a superseded answer can
 * never destroy the model a newer answer is using. Notes may take the model over only while no question is
 * running; otherwise both sides get a named busy reason instead of a second Qwen instance.
 */
internal class TextRuntimeCache {

    private class Entry(
        val sessionId: String,
        val key: String,
        val managed: ManagedTextGenerator
    )

    private val lifecycle = Mutex()
    private val lock = Any()
    private var owner: TextOwner? = null
    private var current: Entry? = null
    private val retired = mutableListOf<Entry>()

    fun cached(sessionId: String, key: String): TextGenerator? = synchronized(lock) {
        current?.takeIf { it.sessionId == sessionId && it.key == key }?.managed
    }

    /**
     * Return the cached generator for this session/key, or retire the old one and open [open].
     * [local] claims the one-text-model owner because a local generator occupies the Qwen pack.
     */
    suspend fun query(
        sessionId: String,
        key: String,
        local: Boolean,
        open: suspend () -> OpenedTextRuntime
    ): TextGenerator {
        cached(sessionId, key)?.let { return it }
        return lifecycle.withLock {
            cached(sessionId, key)?.let { return@withLock it }
            drainLocked()
            synchronized(lock) { current }?.let { existing ->
                retireLocked(existing)
                drainLocked()
            }
            if (local) claimQueryLocked()
            val opened = open()
            val managed = ManagedTextGenerator(opened.generator, opened.onClosed)
            synchronized(lock) {
                current = Entry(sessionId, key, managed)
                if (local) owner = TextOwner.QUERY
            }
            managed
        }
    }

    /** Take the text model for a notes run, retiring an idle resident question generator first. */
    suspend fun beginNotes(): String? = lifecycle.withLock {
        drainLocked()
        synchronized(lock) { current }?.let { existing ->
            if (existing.managed.hasActiveCall()) return@withLock QUERY_IS_ANSWERING
            retireLocked(existing)
            drainLocked()
        }
        synchronized(lock) {
            if (owner == TextOwner.NOTES) return@withLock NOTES_ALREADY_RUNNING
            owner = TextOwner.NOTES
        }
        null
    }

    fun endNotes() {
        synchronized(lock) { if (owner == TextOwner.NOTES) owner = null }
    }

    /** Preflight for a user action; null means the action can take or reuse the model. */
    fun busyReason(owner: TextOwner): String? = synchronized(lock) {
        tidyLocked()
        when (owner) {
            TextOwner.NOTES -> if (this.owner == TextOwner.QUERY && queryActiveLocked()) QUERY_IS_ANSWERING else null
            TextOwner.QUERY -> if (this.owner == TextOwner.NOTES) NOTES_IS_RUNNING else null
        }
    }

    /**
     * Retire the resident generator for [sessionId], or every generator when null. Scoped by session so a
     * superseded answer cannot close the newer generator another meeting is already using.
     */
    fun closeQuery(sessionId: String?) {
        synchronized(lock) {
            val entry = current ?: return
            if (sessionId != null && entry.sessionId != sessionId) return
            current = null
            retired += entry
            entry.managed.retire()
        }
    }

    /** Observe any open that was still pending when a competing stage requested eviction. */
    suspend fun retireAll() = lifecycle.withLock {
        synchronized(lock) { current }?.let { retireLocked(it) }
        drainLocked()
    }

    suspend fun drain() {
        lifecycle.withLock { drainLocked() }
    }

    private suspend fun drainLocked() {
        val pending = synchronized(lock) { retired.toList() }
        pending.forEach { it.managed.awaitClosed() }
        synchronized(lock) {
            retired.removeAll { it.managed.isClosed() }
            tidyLocked()
        }
    }

    private fun retireLocked(entry: Entry) {
        synchronized(lock) {
            if (current === entry) current = null
            retired += entry
        }
        entry.managed.retire()
    }

    /** A question generator that is only cached (not generating) no longer owns the model. */
    private fun tidyLocked() {
        if (current == null && owner == TextOwner.QUERY && retired.all { it.managed.isClosed() }) {
            owner = null
        }
    }

    private fun queryActiveLocked(): Boolean =
        current?.managed?.hasActiveCall() == true || retired.any { it.managed.hasActiveCall() }

    private fun claimQueryLocked() {
        check(owner != TextOwner.NOTES) { NOTES_IS_RUNNING }
    }

    private companion object {
        const val QUERY_IS_ANSWERING = "The text model is answering a question; try again when it finishes"
        const val NOTES_IS_RUNNING = "The text model is generating notes; suggestions and questions resume after"
        const val NOTES_ALREADY_RUNNING = "Another notes run is still finishing"
    }
}
