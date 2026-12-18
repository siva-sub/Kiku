package com.kiku.pipeline.gateway

import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.LiveCommit
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.ProviderStreamingAsr
import com.kiku.pipeline.asr.SpeechSpan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

/** The application has no transport access. Each fork must acquire its own frozen ASR route. */
fun onlineSpeechSlot(gateway: ProviderGateway, sessionId: String, provider: ProviderClass): ProviderStreamingAsr =
    OnlineStreamingAsr(gateway, sessionId, provider, SpeechSocket.client)

/**
 * Serial on the inference worker. VAD owns endpointing even when the provider emits early finals. A
 * discarded window is flushed and drained, not merely cleared locally: its late results must not
 * reappear in the next segment, and reconnecting would reset the provider’s speaker identities.
 */
internal class OnlineStreamingAsr(
    private val gateway: ProviderGateway,
    private val sessionId: String,
    private val provider: ProviderClass,
    private val client: OkHttpClient,
    private val timeoutMs: Long = 8_000,
    private val tickMs: Long = 4_000,
) : ProviderStreamingAsr {
    override val displayName = if (provider == ProviderClass.DEEPGRAM) "Deepgram (online)" else "ElevenLabs (online)"
    override val capabilities = AsrCapabilities(streaming = true)
    private var session: LiveSpeechSession? = null
    private var discarded: Deferred<LiveCommit>? = null

    override fun status(): SlotStatus {
        val active = session ?: return SlotStatus.Error("Speech socket not started", "ASR_CLOSED")
        return if (active.failure == null) SlotStatus.Ready else SlotStatus.Error("Speech stream failed", "ASR_FAILED")
    }

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        onStatus(displayName)
        onProgress(1.0)
    }

    override fun startStream() {
        close()
        val grant = gateway.streamingGrant(sessionId, provider)
        val active = LiveSpeechSession(gateway, grant, client, tickMs)
        session = active
        checked { active.open(timeoutMs) }
    }

    override suspend fun accept(samples: FloatArray): String = checked {
        currentCoroutineContext().ensureActive()
        discarded?.let { await(it) }
        discarded = null
        active().accept(samples)
    }

    override fun isEndpoint(): Boolean = false

    override suspend fun finishSegment(): String = finish()?.text.orEmpty()

    override suspend fun finishTurns(span: SpeechSpan): List<LiveSegment> =
        finish()?.segments(span).orEmpty()

    override fun resetStream() {
        checked { discarded = session?.commit() }
    }

    override fun fork(): ProviderStreamingAsr =
        OnlineStreamingAsr(gateway, sessionId, provider, client, timeoutMs, tickMs)

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        try {
            startStream()
            accept(samples)
            return finishSegment()
        } finally {
            close()
        }
    }

    override fun close() {
        discarded = null
        session?.close()
        session = null
    }

    private fun active() = checkNotNull(session) { "Speech socket not started" }

    private suspend fun finish(): LiveCommit? = checked {
        if (discarded == null) active().commit()?.let { await(it) } else null
    }

    private suspend fun await(result: Deferred<LiveCommit>): LiveCommit {
        withTimeoutOrNull(timeoutMs) { result.await() }?.let { return it }
        active().finishIfStable()
        if (result.isCompleted) return result.await()
        throw ProviderTransportException("Timed out waiting for a final speech result")
    }

    private inline fun <T> checked(action: () -> T): T {
        try {
            return action()
        } catch (error: ProviderFailureException) {
            session?.fail(error)
            throw error
        } catch (cancelled: CancellationException) {
            close()
            throw cancelled
        }
    }
}
