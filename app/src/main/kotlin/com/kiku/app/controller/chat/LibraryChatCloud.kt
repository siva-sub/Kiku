package com.kiku.app.controller.chat

import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ProviderActions
import com.kiku.app.controller.requestThinking
import com.kiku.app.controller.tuningFor
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatPreparedCheck
import com.kiku.pipeline.chat.ChatTurn
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.gateway.ProviderReadiness
import com.kiku.pipeline.gateway.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/**
 * The cloud half of manual library chat: consent, frozen-request checks and the one gateway call.
 *
 * Consent belongs to a virtual session derived from the conversation id, frozen scope revision and scope epoch.
 * Changing the conversation, scope or provider revokes the previous grant, so an old grant can never authorise a
 * different excerpt set. The exact [ChatTurn.request] is validated immediately before consent and again after
 * the consent await; a scope change in between fails closed and transmits nothing. Egress is always audited in
 * the chat journal, including records for a conversation with no meeting markdown.
 */
internal class LibraryChatCloud(
    private val env: AppEnvironment,
    private val providers: ProviderActions,
    private val log: ChatEgressLog
) {
    private var lastKey: String? = null
    private var lastRouting: String? = null

    fun revokeIfRoutingChanged() {
        val routing = routing()
        if (lastRouting != null && lastRouting != routing) {
            lastKey?.let { env.gateway.revokeAll(it) }
            lastKey = null
        }
        lastRouting = routing
    }

    fun revokeConversation(conversationId: String, scopeRevision: String, scopeEpoch: Long) {
        val key = LibraryChatEgressKey.of(conversationId, scopeRevision, scopeEpoch)
        if (key == lastKey) {
            env.gateway.revokeAll(key)
            lastKey = null
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount") // every early return is one named outcome
    suspend fun send(
        turn: ChatTurn,
        engine: GroundedChatEngine,
        deadlineMs: Long,
        ticketValid: () -> Boolean
    ): CloudResult {
        val providerId = env.gateway.selected(Role.CHAT).id.value
        validate(turn, engine)?.let { return CloudResult(it, scopeChangedError(it)) }
        val readiness = env.gateway.readiness(Role.CHAT)
        if (readiness is ProviderReadiness.NotReady) {
            return CloudResult(
                engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                    ChatFailureStage.PREPARATION), providerId),
                "Cloud chat is not ready: ${readiness.code.name}; choose a usable provider in Settings"
            )
        }
        val request = turn.request
        val key = LibraryChatEgressKey.of(request.conversationId, request.scope.revision, request.scopeEpoch)
        val routing = routing()
        if (key != lastKey || routing != lastRouting) {
            lastKey?.let { env.gateway.revokeAll(it) }
        }
        lastKey = key
        lastRouting = routing
        val bytes = (request.systemPrompt + request.prompt).toByteArray(Charsets.UTF_8).size.toLong()
        val granted = providers.ensureConsent(Role.CHAT, key, bytes)
        if (!ticketValid()) {
            return CloudResult(cancelled(turn, engine, providerId), null)
        }
        if (!granted) {
            return CloudResult(
                engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                    ChatFailureStage.PREPARATION), providerId),
                "Cloud chat stayed on this device: consent was refused; your question is saved"
            )
        }
        validate(turn, engine)?.let { return CloudResult(it, scopeChangedError(it)) }
        val started = System.nanoTime()
        var failure: String? = null
        try {
            val answer = try {
                withTimeoutOrNull(deadlineMs) {
                    val settings = env.snapshot.value
                    env.gateway.chat(Role.CHAT, key, request.systemPrompt, request.prompt, request.maxTokens,
                        thinking = settings.requestThinking(Role.CHAT), tuning = settings.tuningFor(Role.CHAT))
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { cancelled(turn, engine, providerId) }
                throw cancelled
            } catch (error: ProviderFailureException) {
                failure = "Cloud chat failed: ${error.failureCode.name}; no other provider was tried"
                return CloudResult(
                    engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                        ChatFailureStage.GENERATION), providerId), failure
                )
            } catch (_: Exception) {
                return CloudResult(
                    engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                        ChatFailureStage.GENERATION), providerId),
                    "Cloud chat failed without changing provider; your question is saved"
                )
            } ?: return CloudResult(
                engine.fail(turn, ChatFailure(ChatFailureReason.TIMED_OUT, ChatFailureStage.GENERATION),
                    providerId),
                "Cloud chat timed out; your question is saved"
            )
            if (!ticketValid()) return CloudResult(cancelled(turn, engine, providerId), null)
            return CloudResult(
                engine.complete(turn, answer.text, providerId, (System.nanoTime() - started) / 1_000_000),
                failure
            )
        } finally {
            audit(turn, key)
        }
    }

    private fun validate(turn: ChatTurn, engine: GroundedChatEngine): ChatTurnResult? =
        when (val check = engine.validatePrepared(turn)) {
            ChatPreparedCheck.Ready -> null
            is ChatPreparedCheck.Rejected -> engine.fail(
                turn, check.failure, env.gateway.selected(Role.CHAT).id.value
            )
        }

    private fun cancelled(turn: ChatTurn, engine: GroundedChatEngine, providerId: String): ChatTurnResult =
        engine.fail(turn, ChatFailure(ChatFailureReason.CANCELLED, ChatFailureStage.GENERATION), providerId)

    private fun scopeChangedError(result: ChatTurnResult): String? =
        if (result is ChatTurnResult.Finished &&
            result.turn.assistantMessage.failure?.reason == ChatFailureReason.SCOPE_CHANGED
        ) {
            "The chosen scope changed before sending; nothing left this phone. Ask again to use the new scope"
        } else {
            null
        }

    private fun audit(turn: ChatTurn, key: String) {
        try {
            log.append(turn.request.conversationId, turn.request, env.gateway.auditRecordsFor(key))
        } catch (_: Exception) {
            env.update { it.copy(error = "Chat egress was sent but its audit record could not be written") }
        }
    }

    private fun routing(): String = listOf(
        env.gateway.selected(Role.CHAT).id.value,
        env.gateway.endpoint(Role.CHAT).orEmpty(),
        env.gateway.model(Role.CHAT).orEmpty(),
        env.gateway.hasKey(Role.CHAT).toString()
    ).joinToString("|")
}

internal data class CloudResult(val result: ChatTurnResult, val error: String?)

internal object LibraryChatEgressKey {
    /**
     * The gateway only needs a stable, non-blank virtual session. Including the frozen scope revision and epoch
     * means a new meeting, a changed selected set or an explicit scope refresh cannot reuse an old grant.
     */
    fun of(conversationId: String, scopeRevision: String, scopeEpoch: Long): String =
        "chat-" + digest("$conversationId\u001F$scopeRevision\u001F$scopeEpoch").take(40)

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
}
