package com.kiku.pipeline.gateway

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class DeepgramLiveSessionTest {

    private lateinit var server: MockWebServer
    private val requestPath = AtomicReference<String>()
    private val authorization = AtomicReference<String>()
    private val binarySize = AtomicReference<Int>()
    private val controlMessages = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val closed = CountDownLatch(1)

    @Before
    fun start() {
        server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                webSocket.send("""{"type":"Metadata","request_id":"x"}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                controlMessages += text
                if (text.contains("CloseStream")) closed.countDown()
                if (text.contains("Finalize")) {
                    webSocket.send("""{"type":"Results","is_final":true,"speech_final":true,"start":0,
                        "duration":0.1,"channel":{"alternatives":[{"transcript":"flushed","words":[]}]}}""")
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                binarySize.set(bytes.size)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        }))
        server.start()
    }

    @After
    fun stop() {
        server.shutdown()
    }

    @Test
    fun `an explicit grant is required outside the synthetic loopback transport`() {
        org.junit.Assert.assertThrows(EgressNotPermittedException::class.java) {
            DeepgramLiveSession("wss://speech.example.test/v1/listen", "test", onEvent = {})
        }
    }

    @Test
    fun `an unresponsive peer cannot retain the socket after graceful close`() {
        val call = AtomicReference<okhttp3.Call>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            call.set(chain.call())
            chain.proceed(chain.request())
        }.build()
        val release = CountDownLatch(1)
        MockWebServer().use { silent ->
            silent.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    release.await(4, TimeUnit.SECONDS)
                    webSocket.close(1000, null)
                }
            }))
            val url = DeepgramProtocol.streamUrl(silent.url("/").toString(), "nova-3", diarize = false)
            val session = DeepgramLiveSession(url, "test", client, onEvent = {})
            try {
                assertTrue(session.open())
                session.close()
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeout(3_000) {
                        while (!call.get().isCanceled()) kotlinx.coroutines.delay(25)
                    }
                }
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `open timeout is not a successful connection and the socket cannot queue audio`() {
        MockWebServer().use { slow ->
            slow.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            val url = DeepgramProtocol.streamUrl(slow.url("/").toString(), "nova-3", diarize = false)
            val session = DeepgramLiveSession(url, "test", onEvent = {})
            try {
                assertTrue(!session.open(timeoutMs = 100))
                assertTrue(!session.send(floatArrayOf(0.3f)))
            } finally {
                session.cancel()
            }
        }
    }

    @Test
    fun `socket refuses redirects outside the configured route`() {
        MockWebServer().use { start ->
            start.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/elsewhere")))
            val url = DeepgramProtocol.streamUrl(start.url("/").toString(), "nova-3", diarize = false)
            val session = DeepgramLiveSession(url, "test", onEvent = {})
            try {
                assertTrue(!session.open())
                assertEquals(0, server.requestCount)
            } finally {
                session.cancel()
            }
        }
    }

    @Test
    fun socketSendsAuthPcmAndReceivesResults() {
        val events = mutableListOf<DeepgramEvent>()
        val finalLatch = CountDownLatch(1)
        val url = DeepgramProtocol.streamUrl(server.url("/").toString(), "nova-3", diarize = true)
        val session = DeepgramLiveSession(
            url, "test-key", OkHttpClient(),
            onEvent = {
                events += it
                if (it is DeepgramEvent.Results && it.isFinal) finalLatch.countDown()
            }
        )
        try {
            assertTrue("socket should connect", session.open())
            assertTrue(session.send(FloatArray(8) { 0.25f }))
            session.finalize()
            assertTrue("expected a final result", finalLatch.await(3, TimeUnit.SECONDS))
            session.close()
            closed.await(2, TimeUnit.SECONDS)
        } finally {
            session.cancel()
        }
        val request = server.takeRequest(2, TimeUnit.SECONDS)
        requestPath.set(request?.path.orEmpty())
        authorization.set(request?.getHeader("Authorization").orEmpty())
        assertTrue(requestPath.get().startsWith("/v1/listen?"))
        assertTrue(requestPath.get().contains("model=nova-3"))
        assertTrue(requestPath.get().contains("diarize_model=latest"))
        assertEquals("Token test-key", authorization.get())
        assertEquals(16, binarySize.get())
        assertTrue(events.any { it is DeepgramEvent.Results && (it as DeepgramEvent.Results).transcript == "flushed" })
        assertTrue(controlMessages.any { it.contains("Finalize") })
        assertTrue(controlMessages.any { it.contains("CloseStream") })
    }

    @Test
    fun withoutDiarizationTheQueryOmitsSpeakerLabels() {
        val url = DeepgramProtocol.streamUrl(server.url("/").toString(), "nova-3", diarize = false)
        assertTrue(!url.contains("diarize_model"))
    }
}
