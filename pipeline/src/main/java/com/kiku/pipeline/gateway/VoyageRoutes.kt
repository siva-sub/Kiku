package com.kiku.pipeline.gateway

import kotlinx.coroutines.withTimeoutOrNull

/** No durable profile. Each approval belongs either to a single folder pass or to the current meeting. */
internal class VoyageRoutes(
    private val client: OpenAiCompatibleClient,
    private val journal: EgressJournal,
    private val clock: () -> Long
) {
    private class Grant(var key: String?, val documents: Boolean, val rerank: Boolean) {
        val active = mutableSetOf<() -> Unit>()

        fun retire(): List<() -> Unit> {
            key = null
            return active.toList().also { active.clear() }
        }
    }

    private val grants = mutableMapOf<String, Grant>()

    fun grant(sessionId: String, key: String, documents: Boolean, rerank: Boolean) {
        if (sessionId.isBlank() || documents && rerank) denied()
        if (!key.validHeaderKey()) {
            throw EgressNotPermittedException("Invalid Voyage key", ProviderFailureCode.KEY_MISSING)
        }
        replace(sessionId, Grant(key, documents, rerank))
    }

    @Synchronized fun granted(sessionId: String, documents: Boolean): Boolean =
        grants[sessionId]?.documents == documents

    @Synchronized fun rerankGranted(sessionId: String): Boolean = grants[sessionId]?.rerank == true

    fun revoke(sessionId: String) = replace(sessionId, null)

    fun clear() {
        val calls = synchronized(this) { grants.values.flatMap { it.retire() }.also { grants.clear() } }
        disconnect(calls)
    }

    private fun replace(sessionId: String, next: Grant?) {
        val calls = synchronized(this) {
            val retired = grants.remove(sessionId)?.retire().orEmpty()
            if (next != null) grants[sessionId] = next
            retired
        }
        disconnect(calls)
    }

    // A socket can stall or fail independently. Never hold the grant lock during disconnect.
    private fun disconnect(calls: List<() -> Unit>) {
        calls.forEach { runCatching { it() } }
    }

    /** Capture identity before dispatch, so even re-approval with an identical key retires queued work. */
    suspend fun <T> request(sessionId: String, prepare: () -> VoyageWire<T>): List<T> {
        val grant = synchronized(this) { grants[sessionId] } ?: denied()
        val result = withTimeoutOrNull(4_000L) {
            cancellableCall { register ->
                val wire = prepare()
                val task = wire.task
                if (grant.documents != (task == VoyageTask.INDEX) || task == VoyageTask.RERANK && !grant.rerank) {
                    denied()
                }
                val key = synchronized(this@VoyageRoutes) { grant.key } ?: denied()
                val routing = Routing(task.descriptor, task.endpoint, key, task.model, task.endpoint, consented = true)
                issue(grant, wire, routing, sessionId, register)
            }
        } ?: throw ProviderTransportException("Voyage request timed out")
        if (synchronized(this) { grant.key == null }) denied()
        return result
    }

    /** Run on cancellableCall’s IO worker; the last grant check precedes opening the request stream. */
    private fun <T> issue(
        grant: Grant, wire: VoyageWire<T>, routing: Routing, sessionId: String, register: OnChatConnect
    ): List<T> {
        var active: (() -> Unit)? = null
        return try {
            journal.measured(routing, sessionId, clock) {
                client.voyage(wire, routing.apiKey) { disconnect ->
                    register(disconnect)
                    synchronized(this) {
                        if (grant.key == null) denied()
                        active = disconnect
                        grant.active.add(disconnect)
                    }
                }
            }
        } finally {
            synchronized(this) { active?.let(grant.active::remove) }
        }
    }

    private fun denied(): Nothing = throw EgressNotPermittedException("Voyage consent required for this operation")
}
