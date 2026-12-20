package com.kiku.app.controller

import com.kiku.core.SpeakerId
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ProviderFailureCode
import com.kiku.pipeline.gateway.ProviderFailureException
import com.kiku.pipeline.speaker.OwnerMatch
import com.kiku.pipeline.suggest.TriggerDetector
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

internal data class LiveInput(
    val utterance: Utterance,
    val ownerMatch: OwnerMatch?,
    val ownerId: SpeakerId?,
    val epoch: Long,
    val queuedAt: Long = System.nanoTime()
) {
    fun stale(): Boolean = System.nanoTime() - queuedAt > 30_000_000_000L
}

/** Keep at most one unanswered moment during Ask, consent or inference. Never queue backchannel filler. */
internal class PromptInbox {
    private val channel = Channel<LiveInput>(capacity = Channel.CONFLATED)
    val waiting: ReceiveChannel<LiveInput> get() = channel

    fun offer(input: LiveInput) {
        val turn = input.utterance
        if (!turn.hiddenByUser && turn.droppedReason == null && TriggerDetector.detect(turn.displayText) != null) {
            channel.trySend(input)
        }
    }

    fun close() { channel.close() }
    fun cancel() { channel.cancel() }
}

/** Never expose raw gateway failures (which can contain an echo of the request). */
internal fun gateProblem(error: Throwable?): String = when ((error as? ProviderFailureException)?.failureCode) {
    ProviderFailureCode.KEY_MISSING, ProviderFailureCode.HTTP_UNAUTHORIZED -> "Check the Live assistance API key"
    ProviderFailureCode.HTTP_RATE_LIMITED -> "Live assistance rate limit reached"
    ProviderFailureCode.TRANSPORT_FAILED -> "Live assistance connection failed or timed out"
    ProviderFailureCode.MODEL_MISSING, ProviderFailureCode.HTTP_REJECTED -> "Check the Live assistance model"
    ProviderFailureCode.CONSENT_REQUIRED, ProviderFailureCode.CONSENT_REFUSED -> "Sharing not approved"
    null -> if (error == null) "Could not read the model’s relevance check" else "Live assistance engine failed"
    else -> "Check the Live assistance provider"
}
