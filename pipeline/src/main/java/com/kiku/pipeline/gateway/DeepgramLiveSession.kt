package com.kiku.pipeline.gateway

import okhttp3.OkHttpClient

/** Low-level Deepgram socket for the loopback transport probe. Live inference uses the same wire path. */
class DeepgramLiveSession(
    url: String,
    token: String,
    client: OkHttpClient = defaultClient(),
    onEvent: (DeepgramEvent) -> Unit,
    onFailure: (Throwable) -> Unit = {},
) : AutoCloseable {
    init {
        // The unauthenticated harness must never become an alternate production egress path.
        val host = runCatching { java.net.URI(url).host }.getOrNull()
        if (host !in setOf("127.0.0.1", "localhost", "[::1]")) {
            throw EgressNotPermittedException("Live speech requires a gateway grant")
        }
    }

    private val socket = SpeechSocket(
        client, url, "Authorization", "Token $token",
        onText = { onEvent(DeepgramProtocol.event(it)); true },
        onFailure = onFailure,
        gate = { _, enqueue -> enqueue() },
    )

    fun open(timeoutMs: Long = 5_000): Boolean = socket.open(timeoutMs)

    fun send(samples: FloatArray): Boolean = socket.send(samples.pcm16())

    fun finalize() {
        socket.send(FINALIZE)
    }

    override fun close() {
        socket.close(CLOSE_STREAM)
    }

    fun cancel() = socket.cancel()

    companion object {
        internal const val FINALIZE = """{"type":"Finalize"}"""
        internal const val CLOSE_STREAM = """{"type":"CloseStream"}"""
        internal const val KEEP_ALIVE = """{"type":"KeepAlive"}"""

        fun defaultClient(): OkHttpClient = SpeechSocket.client
    }
}
