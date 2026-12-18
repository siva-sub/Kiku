package com.kiku.app.controller

import com.kiku.pipeline.gateway.Role
import kotlinx.coroutines.CompletableDeferred

/**
 * The single consent prompt owned by [ProviderActions].
 *
 * It is pure state so the invalidation rules are testable without Android: a configuration change retires
 * the prompt for that role, and revoking a session retires the prompt waiting on that session. A retired
 * prompt completes false; the waiting request then refuses instead of granting a routing the reader never saw.
 */
internal class EgressConsentPrompts {
    private val lock = Any()
    private var active: Prompt? = null
    private val declined = mutableSetOf<String>()

    class Prompt internal constructor(
        val role: Role,
        val sessionId: String,
        internal val decision: CompletableDeferred<Boolean>
    )

    fun open(role: Role, sessionId: String): Prompt = synchronized(lock) {
        check(active == null) { "a consent prompt is already open" }
        Prompt(role, sessionId, CompletableDeferred()).also { active = it }
    }

    fun allow(role: Role): Boolean = decide({ it.role == role }, true)

    fun refuse(): Boolean = synchronized(lock) {
        val prompt = active ?: return@synchronized false
        val refused = prompt.decision.complete(false)
        if (refused && prompt.role == Role.SUGGESTIONS) declined += prompt.sessionId
        refused
    }

    fun declinedSuggestions(sessionId: String): Boolean = synchronized(lock) { sessionId in declined }

    fun cancelAi() = decide({ it.role != Role.ASR }, false)

    fun cancelRole(role: Role): Boolean = synchronized(lock) {
        if (role == Role.SUGGESTIONS) declined.clear()
        decide({ it.role == role }, false)
    }

    fun cancelSession(sessionId: String): Boolean = synchronized(lock) {
        declined.remove(sessionId)
        decide({ it.sessionId == sessionId }, false)
    }

    fun close(prompt: Prompt) = synchronized(lock) {
        if (active === prompt) active = null
    }

    private fun decide(matches: (Prompt) -> Boolean, verdict: Boolean): Boolean = synchronized(lock) {
        val prompt = active?.takeIf(matches) ?: return@synchronized false
        prompt.decision.complete(verdict)
    }
}
