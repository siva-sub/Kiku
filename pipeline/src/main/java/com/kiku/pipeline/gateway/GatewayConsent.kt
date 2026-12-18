package com.kiku.pipeline.gateway

import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Session grants, keyed by the exact provider, endpoint and model a preview described. */
internal class ConsentLedger {
    private class Session {
        val grants = ConcurrentHashMap<ConsentKey, UUID>()
        val alias by lazy { UUID.randomUUID() }
    }

    private val sessionConsents = ConcurrentHashMap<String, Session>()

    fun grant(sessionId: String, key: ConsentKey) {
        sessionConsents.computeIfAbsent(sessionId) { Session() }.grants.computeIfAbsent(key) { UUID.randomUUID() }
    }

    fun has(sessionId: String, key: ConsentKey): Boolean = sessionConsents[sessionId]?.grants?.containsKey(key) == true

    /** A fresh grant must never re-enable an old socket, even for the same profile and session ID. */
    fun validity(sessionId: String, key: ConsentKey): () -> Boolean {
        val token = checkNotNull(sessionConsents[sessionId]?.grants?.get(key))
        return { sessionConsents[sessionId]?.grants?.get(key) == token }
    }

    /** Random for each consent session; never send a meeting ID or a stable hash of one. */
    fun alias(sessionId: String): UUID? = sessionConsents[sessionId]?.alias

    fun revokeAll(sessionId: String) {
        sessionConsents.remove(sessionId)
    }

    fun revokeRole(role: Role) {
        sessionConsents.values.forEach { session -> session.grants.keys.removeIf { it.role == role } }
    }
}

internal data class ConsentKey(
    val role: Role,
    val providerId: ProviderId,
    val endpoint: String,
    val model: String,
    val keyFingerprint: String,
    val diarize: Boolean
)

/**
 * A non-reversible stand-in for the API key, so a rotated key invalidates a consent preview without the
 * consent object ever carrying the secret.
 */
internal fun keyFingerprint(key: String?): String =
    if (key.isNullOrEmpty()) "" else Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
    )
