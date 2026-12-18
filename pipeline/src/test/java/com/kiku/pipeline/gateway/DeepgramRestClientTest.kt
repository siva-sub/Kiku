package com.kiku.pipeline.gateway

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** The pre-recorded Deepgram path: Token auth, the right query, the raw WAV body and transcript parsing. */
class DeepgramRestClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun start() {
        server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"metadata":{"request_id":"r"},"results":{"channels":[{"alternatives":[
                       {"transcript":"ship it Friday","confidence":0.99,"words":[]}]}]}}"""
                )
        )
        server.start()
    }

    @After
    fun stop() = server.shutdown()

    @Test
    fun postsWavWithTokenAuthAndParsesTranscript() {
        val wav = ByteArray(44 + 3_200) { index -> (index % 251).toByte() }
        val client = object : OpenAiCompatibleClient() {
            override fun networkConnection(target: URL): HttpURLConnection {
                assertEquals("https://api.deepgram.com", "${target.protocol}://${target.host}")
                return server.url(target.file).toUrl().openConnection() as HttpURLConnection
            }
        }
        val result = client.transcribe(
            baseUrl = "https://api.deepgram.com",
            apiKey = "test-key",
            model = "nova-3",
            wav = wav,
            providerClass = ProviderClass.DEEPGRAM
        )
        assertEquals("ship it Friday", result.value.text)
        assertEquals("nova-3", result.value.model)
        val request = server.takeRequest()
        assertTrue(request.path.orEmpty().startsWith("/v1/listen?"))
        assertTrue(request.path.orEmpty().contains("model=nova-3"))
        assertTrue(request.path.orEmpty().contains("smart_format=true"))
        assertTrue(request.path.orEmpty().contains("sample_rate=16000"))
        assertTrue("diarize" !in request.path.orEmpty() && "utterances" !in request.path.orEmpty())
        assertEquals("Token test-key", request.getHeader("Authorization"))
        assertEquals("audio/wav", request.getHeader("Content-Type"))
        assertTrue(request.body.readByteArray().contentEquals(wav))
    }
}
