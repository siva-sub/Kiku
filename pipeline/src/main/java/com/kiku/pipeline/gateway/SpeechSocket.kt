package com.kiku.pipeline.gateway

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Convert one bounded 16 kHz VAD chunk on the inference worker, never on a capture callback. */
internal fun FloatArray.pcm16(): ByteString {
    val buffer = ByteBuffer.allocate(size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (sample in this) buffer.putShort((sample * 32767f).toInt().coerceIn(-32768, 32767).toShort())
    return buffer.array().toByteString()
}

/**
 * Single-use socket. The inference worker waits for the upgrade (and, for Scribe, session_started).
 * OkHttp callbacks never block awaiting the worker. No remote close reasons, headers or bodies escape.
 */
internal class SpeechSocket(
    client: OkHttpClient,
    private val url: String,
    private val header: String,
    private val auth: String,
    private val onText: (String) -> Boolean,
    private val onFailure: (Throwable) -> Unit,
    private val waitForSession: Boolean = false,
    private val gate: (Int, () -> Boolean) -> Boolean,
) {
    private val transport = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
    private val connected = CountDownLatch(1)
    private var closeTimeout: ScheduledFuture<*>? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var stopped = false

    fun open(timeoutMs: Long): Boolean {
        try {
            synchronized(this) {
                if (socket != null || stopped) return false
                gate(0) {
                    val request = Request.Builder().url(url).header(header, auth).build()
                    socket = transport.newWebSocket(request, Listener())
                    true
                }
            }
            if (connected.await(timeoutMs, TimeUnit.MILLISECONDS) && !stopped) return true
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (denied: EgressNotPermittedException) {
            cancel()
            throw denied
        } catch (_: IllegalArgumentException) {
            // OkHttp validation exceptions can include the entire header, including the key.
            cancel()
            throw ProviderProtocolException("Invalid speech streaming configuration")
        }
        cancel()
        return false
    }

    fun send(bytes: ByteString): Boolean = enqueue(bytes.size) { it.send(bytes) }

    fun send(text: String): Boolean = enqueue(text.toByteArray().size) { it.send(text) }

    @Synchronized
    private fun enqueue(size: Int, send: (WebSocket) -> Boolean): Boolean {
        val active = socket ?: return false
        if (stopped || connected.count != 0L) return false
        return gate(size) { send(active) }
    }

    @Synchronized
    fun close(message: String?) {
        if (stopped) return
        val sent = try {
            message == null || send(message)
        } catch (_: EgressNotPermittedException) {
            false
        }
        stopped = true
        if (sent && socket?.close(1000, null) == true) {
            // An unresponsive service must not retain a credentialed reader for OkHttp’s full minute.
            closeTimeout = timers.schedule(::cancel, 1, TimeUnit.SECONDS)
        } else cancel()
        connected.countDown()
    }

    @Synchronized
    fun cancel() {
        stopped = true
        closeTimeout?.cancel(false)
        socket?.cancel()
        socket = null
        connected.countDown()
    }

    private fun fail() {
        synchronized(this) {
            if (stopped) {
                closeTimeout?.cancel(false)
                socket = null
                return
            }
            cancel()
        }
        onFailure(ProviderTransportException("Speech streaming connection failed"))
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!waitForSession) connected.countDown()
        }

        @Suppress("TooGenericExceptionCaught") // Never let untrusted JSON escape the OkHttp reader thread.
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (stopped) return
            try {
                if (onText(text)) connected.countDown()
            } catch (_: RuntimeException) {
                fail()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail()

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = fail()

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = fail()
    }

    companion object {
        val timers = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "kiku-speech-keepalive").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }

        val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .pingInterval(10, TimeUnit.SECONDS)
                .build()
        }
    }
}
