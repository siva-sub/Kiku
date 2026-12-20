package com.kiku.pipeline.gateway

import com.kiku.pipeline.asr.LiveCommit
import com.kiku.pipeline.asr.VadSegmenter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import okhttp3.OkHttpClient
import okio.ByteString
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * One consent-bound socket per stream. The capture/inference worker feeds at most one 12-second VAD
 * window at once. OkHttp delivers messages on its reader thread; this monitor protects both the
 * transcript and the transmitted sample clock, never a network wait. A single daemon schedules idle
 * frames for the at most two streams, removing a task immediately on cancellation.
 */
internal class LiveSpeechSession(
    gateway: ProviderGateway,
    private val grant: StreamingGrant,
    client: OkHttpClient,
    private val tickMs: Long,
) : AutoCloseable {
    private val route = grant.credential
    private val scribe = route.providerClass == ProviderClass.ELEVENLABS
    private val socket = SpeechSocket(
        client,
        if (scribe) ScribeProtocol.streamUrl(route) else
            DeepgramProtocol.streamUrl(route.endpoint, route.model, route.diarize),
        if (scribe) "xi-api-key" else "Authorization",
        if (scribe) route.apiKey else "Token ${route.apiKey}",
        onText = ::message,
        onFailure = { fail() },
        waitForSession = scribe,
        gate = { size, enqueue -> synchronized(gateway) { grant.send(size, enqueue) } },
    )
    private var timer: ScheduledFuture<*>? = null
    private var sent = 0L
    private var lastFrame = System.nanoTime()
    private val aliases = mutableMapOf<Int, Int>()
    private var segment: Segment? = null
    @Volatile private var stopped = false
    @Volatile var failure: ProviderFailureException? = null
        private set

    private class Segment(val start: Long) {
        var partial = ""
        val finals = mutableListOf<String>()
        val turns = mutableListOf<AsrTurn>()
        var finalizedThrough = 0L
        var scribeIndex: Int? = null
        var committing = false
        val done = CompletableDeferred<LiveCommit>()

        val text: String get() = (finals + partial).joinToString(" ").trim()
    }

    fun open(timeoutMs: Long) {
        if (!socket.open(timeoutMs)) {
            throw failure ?: ProviderTransportException("Speech streaming handshake failed")
        }
        synchronized(this) {
            checkActive()
            timer = SpeechSocket.timers.scheduleWithFixedDelay(::keepAlive, tickMs, tickMs, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized
    fun accept(samples: FloatArray): String {
        checkActive()
        if (samples.isEmpty()) return segment?.text.orEmpty()
        val current = segment ?: Segment(sent).also { segment = it }
        check(!current.committing)
        val bytes = samples.pcm16()
        queued(if (scribe) socket.send(ScribeProtocol.audio(bytes)) else socket.send(bytes))
        sent += samples.size
        return current.text
    }

    @Synchronized
    fun commit(): Deferred<LiveCommit>? {
        checkActive()
        val current = segment ?: return null
        if (!current.committing) {
            current.committing = true
            when {
                scribe -> queued(socket.send(ScribeProtocol.audio(ByteString.EMPTY, commit = true)))
                // Deepgram need not acknowledge Finalize if it has no buffered audio.
                current.finalizedThrough >= sent -> complete(current)
                else -> queued(socket.send(DeepgramLiveSession.FINALIZE))
            }
        }
        return current.done
    }

    @Synchronized
    private fun message(text: String): Boolean {
        if (stopped) return false
        if (text.length > 1_048_576) {
            fail()
            return false
        }
        if (!scribe) {
            val event = DeepgramProtocol.event(text, route.diarize)
            if (event is DeepgramEvent.Failure) fail() else segment?.let { deepgram(it, event) }
            return false
        }
        val event = ScribeProtocol.event(text, route.diarize, segment?.finals?.singleOrNull())
        when (event) {
            ScribeEvent.Failure -> fail()
            is ScribeEvent.Merged -> merge(event)
            else -> segment?.let { scribe(it, event) }
        }
        return event == ScribeEvent.Ready
    }

    /** speech_final is a provider endpoint, not necessarily the end of our local VAD window. */
    private fun deepgram(current: Segment, event: DeepgramEvent) {
        when {
            event == DeepgramEvent.Finalized && current.committing -> complete(current)
            event !is DeepgramEvent.Results -> return
            // A no-audio flush may be timestamped at this window’s starting boundary.
            event.fromFinalize && current.committing && event.transcript.isBlank() -> complete(current)
            !event.isFinal -> current.partial = event.transcript
            else -> deepgramFinal(current, event)
        }
    }

    private fun deepgramFinal(current: Segment, event: DeepgramEvent.Results) {
        val through = ((event.startSeconds + event.durationSeconds) * VadSegmenter.SAMPLE_RATE_HZ).toLong()
        // A zero-duration flush can carry final words at the new window’s origin. A timed
        // result ending there still belongs to the previous window and must not be repeated.
        val originFlush = event.fromFinalize && current.committing && event.durationSeconds == 0.0 &&
            through == current.start
        if (through in 1..current.start && !originFlush) return
        current.finalizedThrough = maxOf(through, current.finalizedThrough)
        current.partial = ""
        if (event.transcript.isNotBlank()) {
            current.finals += event.transcript.trim()
            current.turns += event.turns
        }
        if (current.committing && (event.fromFinalize || through >= sent)) complete(current)
    }

    private fun scribe(current: Segment, event: ScribeEvent) {
        when (event) {
            is ScribeEvent.Partial -> if (current.scribeIndex == null) current.partial = event.text
            is ScribeEvent.Committed -> if (current.committing && current.scribeIndex == null) {
                current.partial = ""
                current.finals += event.text
                current.scribeIndex = event.index
                if (!route.diarize || event.index == null) complete(current)
            }
            is ScribeEvent.Diarized -> if (event.index == current.scribeIndex) {
                // Align the committed words, never a revised draft, minus verified audio-event tokens.
                event.speechText?.let { current.finals[0] = it }
                current.turns += event.turns
                complete(current)
            }
            else -> Unit
        }
    }

    private fun merge(event: ScribeEvent.Merged) {
        val target = aliases[event.to] ?: event.to
        if (event.from == target) return
        aliases.replaceAll { _, value -> if (value == event.from) target else value }
        aliases[event.from] = target
    }

    private fun complete(current: Segment) {
        segment = null
        current.done.complete(LiveCommit(current.finals.joinToString(" ").trim(), current.start,
            current.turns, aliases.toMap()))
    }

    /** Scribe speaker IDs may be late; Deepgram may not acknowledge an already flushed endpoint. */
    @Synchronized
    fun finishIfStable() {
        val current = segment ?: return
        val stable = if (scribe) current.scribeIndex != null
            else current.finals.isNotEmpty() && current.partial.isBlank()
        if (stable) complete(current)
    }

    @Synchronized
    private fun keepAlive() {
        if (stopped) return
        try {
            if (!scribe) {
                queued(socket.send(DeepgramLiveSession.KEEP_ALIVE))
            } else if (System.nanoTime() - lastFrame >= TimeUnit.MILLISECONDS.toNanos(tickMs)) {
                // Scribe drops an idle client after 15 s. A small synthetic silence frame counts on
                // the provider clock (not the local tape) and in the same consent-bound byte audit.
                queued(socket.send(silence))
                sent += SILENCE_SAMPLES
            }
        } catch (error: ProviderFailureException) {
            fail(error)
        }
    }

    private fun queued(accepted: Boolean) {
        if (!accepted) throw ProviderTransportException("Speech socket refused a frame")
        lastFrame = System.nanoTime()
    }

    private fun checkActive() {
        failure?.let { throw it }
        check(!stopped) { "Speech socket is closed" }
    }

    @Synchronized
    fun fail(error: ProviderFailureException = ProviderTransportException("Speech streaming failed")) {
        if (stopped) return
        failure = error
        close()
    }

    @Synchronized
    override fun close() {
        if (stopped) return
        stopped = true
        timer?.cancel(false)
        timer = null
        try {
            if (failure != null || segment != null) socket.cancel()
            else socket.close(if (scribe) null else DeepgramLiveSession.CLOSE_STREAM)
        } finally {
            grant.close()
            segment?.done?.completeExceptionally(failure ?: ProviderTransportException("Speech stream closed"))
            segment = null
        }
    }

    private companion object {
        const val SILENCE_SAMPLES = 320
        val silence = ScribeProtocol.audio(FloatArray(SILENCE_SAMPLES).pcm16())
    }
}
