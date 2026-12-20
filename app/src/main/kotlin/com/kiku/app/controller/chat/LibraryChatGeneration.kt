// Native/model boundaries throw platform exceptions that become one named, content-free chat failure.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller.chat

import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ModelStage
import com.kiku.app.controller.TextOwner
import com.kiku.app.controller.TextRuntimes
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatPreparedCheck
import com.kiku.pipeline.chat.ChatBudget
import com.kiku.pipeline.chat.ChatTurn
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * One prepared turn's runtime path: local grammar-constrained text or the validated gateway exchange.
 *
 * It owns no store decisions. The engine remains the only writer of durable message state, and a generation
 * ticket makes every completion after cancel/scope/open/delete a no-op.
 */
internal class LibraryChatGeneration(
    private val env: AppEnvironment,
    private val textRuntimes: TextRuntimes,
    private val engine: GroundedChatEngine,
    private val slot: ChatGeneratorSlot,
    private val cloud: LibraryChatCloud,
    private val budget: ChatBudget,
    private val ticket: AtomicLong
) {
    private val lock = Any()
    private var activeTurn: ChatTurn? = null
    private var activeProviderId: String? = null

    fun active(): ChatTurn? = synchronized(lock) { activeTurn }

    fun activeProviderId(): String? = synchronized(lock) { activeProviderId }

    fun clear() = synchronized(lock) {
        activeTurn = null
        activeProviderId = null
    }

    suspend fun answer(
        generation: Long,
        turn: ChatTurn,
        onFinished: (String?) -> Unit
    ) {
        val providerId = providerId()
        synchronized(lock) {
            activeTurn = turn
            activeProviderId = providerId
        }
        try {
            cloud.revokeIfRoutingChanged()
            when (env.gateway.selected(Role.CHAT).providerClass) {
                ProviderClass.ON_DEVICE -> env.modelLane.run(ModelStage.CHAT) {
                    answerLocal(generation, turn, providerId, onFinished)
                }
                ProviderClass.LOCAL_SERVER, ProviderClass.NETWORK ->
                    answerCloud(generation, turn, onFinished)
                else -> {
                    engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                        ChatFailureStage.PREPARATION), providerId)
                    finish(generation, "The selected provider class cannot answer chat", onFinished)
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                engine.fail(turn, ChatFailure(ChatFailureReason.CANCELLED, ChatFailureStage.GENERATION), providerId)
            }
            throw cancelled
        } catch (_: Exception) {
            engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE, ChatFailureStage.GENERATION),
                providerId)
            finish(generation, "Chat runtime failed; your question is saved", onFinished)
        } finally {
            slot.clear()
            clear()
        }
    }

    private suspend fun answerLocal(
        generation: Long,
        turn: ChatTurn,
        providerId: String,
        onFinished: (String?) -> Unit
    ) {
        if (!current(generation)) return
        when (val check = engine.validatePrepared(turn)) {
            is ChatPreparedCheck.Rejected -> {
                engine.fail(turn, check.failure, providerId)
                return finish(generation, null, onFinished)
            }
            ChatPreparedCheck.Ready -> Unit
        }
        textRuntimes.textBusyReason(TextOwner.QUERY)?.let { reason ->
            engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                ChatFailureStage.PREPARATION), providerId)
            return finish(generation, reason, onFinished)
        }
        val generator = try {
            textRuntimes.chatGenerator(turn.request.conversationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            engine.fail(turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE,
                ChatFailureStage.PREPARATION), providerId)
            return finish(
                generation,
                "Chat model unavailable: ${failure.message ?: "the local model could not open"}",
                onFinished
            )
        }
        slot.use(GrammarChatGenerator(generator, turn.request) { stage ->
            env.update { snapshot ->
                val chat = snapshot.chat.withProgress(turn.assistantMessage, stage, current(generation))
                if (chat === snapshot.chat) snapshot else snapshot.copy(chat = chat)
            }
        })
        val quality = generator.providerId == com.kiku.ml.text.GemmaNotesGenerator.ID
        try {
            val result = engine.answer(turn, if (quality) 180_000L else LOCAL_CHAT_DEADLINE_MS)
            finish(generation, failureText(result), onFinished)
        } finally {
            // Drain even a successful answer. A later turn must not pin gigabytes between actions.
            textRuntimes.releaseQuery(turn.request.conversationId)
        }
    }

    private suspend fun answerCloud(generation: Long, turn: ChatTurn, onFinished: (String?) -> Unit) {
        val outcome = cloud.send(turn, engine, budget.deadlineMs) { current(generation) }
        finish(generation, outcome.error ?: failureText(outcome.result), onFinished)
    }

    private fun finish(generation: Long, message: String?, onFinished: (String?) -> Unit) {
        if (!current(generation)) return
        onFinished(message)
    }

    private fun failureText(result: ChatTurnResult): String? =
        (result as? ChatTurnResult.Finished)
            ?.turn?.assistantMessage?.failure
            ?.let { LibraryChatProjection.errorFor(it, LibraryChatProjection.modelName(env)) }

    private fun current(generation: Long): Boolean = generation == ticket.get()

    private fun providerId(): String = env.gateway.selected(Role.CHAT).id.value
}
