package com.kiku.pipeline.gateway

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The OpenAI-compatible wire shape and the redirect refusal. Every test uses a loopback server, so it
 * proves the adapter without a provider, a key, or a byte of meeting content leaving the machine.
 */
class OpenAiCompatibleClientTest {

    private val client = OpenAiCompatibleClient(connectTimeoutMs = 2_000, readTimeoutMs = 2_000)

    @Test
    fun `chat sends the fixed path, the model and the key, then parses usage`() {
        val seen = arrayOfNulls<String>(4)
        withServer({ exchange ->
            seen[0] = exchange.requestURI.path
            seen[1] = exchange.requestHeaders.getFirst("Authorization")
            seen[2] = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(exchange, 200, """{"model":"m","choices":[{"message":{"content":"hi"}}],"usage":{"prompt_tokens":3,"completion_tokens":1}}""")
        }) { base ->
            val result = client.chat("$base/v1", "sk-test", "m", ChatPayload("system", "prompt", 8))
            assertEquals("/v1/chat/completions", seen[0])
            assertEquals("Bearer sk-test", seen[1])
            assertTrue(seen[2].orEmpty().contains("\"max_tokens\":8"))
            assertEquals("hi", result.value.text)
            assertEquals(3, result.value.promptTokens)
            assertEquals(1, result.value.completionTokens)
            assertTrue(result.bytesOut > 0)
        }
    }

    @Test
    fun `malformed, partial and reasoning-only replies fail safely without losing the byte audit`() {
        listOf(
            """{"choices":"sensitive"}""",
            """{"choices":[{"message":"sensitive"}]}""",
            """{"choices":[{"message":{"content":false}}]}""",
            """{"choices":[{"message":{"content":"  ","reasoning_content":"sensitive"}}]}""",
            """{"choices":[{"message":{"content":"sensitive"},"finish_reason":"length"}]}""",
            """{"choices":[{"message":{"content":"sensitive"}}],"usage":{"prompt_tokens":"sensitive"}}"""
        ).forEach { body ->
            withServer({ exchange -> respond(exchange, 200, body) }) { base ->
                val failure = assertThrows(ProviderProtocolException::class.java) {
                    client.chat(base, "sk", "model", ChatPayload("system", "question"))
                }
                assertTrue(failure.bytesOut > 0)
                assertFalse(failure.message.orEmpty().contains("sensitive"))
            }
        }
    }

    @Test
    fun `DeepSeek disables thinking on its own host only`() {
        val payload = ChatPayload("system", "prompt", 120)
        fun body(baseUrl: String) = JsonParser.parseString(
            ChatCompletions(baseUrl, "deepseek-v4-flash", payload).encode().decodeToString()
        ).asJsonObject
        listOf("https://api.deepseek.com", "https://api.deepseek.com/v1").forEach { base ->
            val request = body(base)
            assertEquals("disabled", request.getAsJsonObject("thinking").get("type").asString)
            assertEquals(120, request.get("max_tokens").asInt)
            assertFalse(request.get("stream").asBoolean)
        }
        assertFalse(body("https://api.deepseek.com.example.test/v1").has("thinking"))
        assertFalse(body("https://gateway.example.test/v1").has("thinking"))
    }

    @Test
    fun `canceling a live request aborts a stalled response and keeps the byte audit`() {
        val sent = CompletableDeferred<Int>()
        val release = CountDownLatch(1)
        withServer({ exchange ->
            sent.complete(exchange.requestBody.readBytes().size)
            release.await(5, TimeUnit.SECONDS)
            exchange.close()
        }) { base ->
            val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore())
            gateway.configure(Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER, base, "model", null, true)
            try {
                runBlocking {
                    val job = launch(Dispatchers.IO) { gateway.chat(Role.SUGGESTIONS, "meeting", "s", "p") }
                    withTimeout(2_000) { sent.await() }
                    withTimeout(1_000) { job.cancelAndJoin() }
                    assertEquals(sent.await().toLong(), gateway.auditRecordsFor("meeting").single().bytesOut)
                }
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `embeddings are returned in input order, not provider order`() {
        withServer({ exchange ->
            respond(
                exchange, 200,
                """{"data":[{"index":1,"embedding":[0.25,0.5]},{"index":0,"embedding":[0.75]}]}"""
            )
        }) { base ->
            val result = client.embed("$base", "", "m", listOf("first", "second"))
            assertEquals(listOf(0.75f), result.value[0])
            assertEquals(listOf(0.25f, 0.5f), result.value[1])
        }
    }

    @Test
    fun `transcription is a multipart file upload with the configured model`() {
        var body = ""
        withServer({ exchange ->
            body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(exchange, 200, """{"text":"hello","model":"m"}""")
        }) { base ->
            val result = client.transcribe("$base/v1", "sk", "m", ByteArray(32) { 1 }, language = "en")
            assertEquals("hello", result.value.text)
            assertTrue(body.contains("name=\"file\"; filename=\"audio.wav\""))
            assertTrue(body.contains("name=\"model\""))
            assertTrue(body.contains("Content-Type: audio/wav"))
        }
    }

    @Test
    fun `a redirect is refused and the second host is never contacted`() {
        val secondHits = AtomicInteger()
        withServer({ exchange ->
            if (exchange.requestURI.path == "/final") secondHits.incrementAndGet()
            exchange.responseHeaders.add("Location", "/final")
            respond(exchange, 302, "")
        }) { base ->
            try {
                client.chat("$base", "sk", "m", ChatPayload("s", "p"))
                throw AssertionError("a redirect must not be followed")
            } catch (expected: ProviderHttpException) {
                assertEquals(302, expected.code)
            }
        }
        assertEquals(0, secondHits.get())
    }

    @Test
    fun `an HTTP error never exposes the provider body`() {
        withServer({ exchange ->
            respond(exchange, 401, """{"error":{"message":"secret transcript fragment"}}""")
        }) { base ->
            try {
                client.chat("$base", "sk", "m", ChatPayload("s", "p"))
                throw AssertionError("expected an HTTP error")
            } catch (expected: ProviderHttpException) {
                assertEquals(401, expected.code)
                assertFalse(expected.message.orEmpty().contains("transcript"))
            }
        }
    }

    @Test
    fun `a trailing slash still lands on one fixed path with the selected model`() {
        var path = ""
        var body = ""
        withServer({ exchange ->
            path = exchange.requestURI.path
            body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            respond(exchange, 200, """{"choices":[{"message":{"content":"ok"}}]}""")
        }) { base ->
            client.chat("$base/v1/", "sk-test", "selected-model", ChatPayload("s", "p"))
        }
        assertEquals("/v1/chat/completions", path)
        assertTrue(body.contains("\"model\":\"selected-model\""))
    }

    @Test
    fun `the model listing is a GET to the fixed path with the same key`() {
        var method = ""
        var path = ""
        var auth = ""
        withServer({ exchange ->
            method = exchange.requestMethod
            path = exchange.requestURI.path
            auth = exchange.requestHeaders.getFirst("Authorization")
            respond(exchange, 200, """{"data":[{"id":"one"},{"id":"selected-model"}]}""")
        }) { base ->
            val result = client.models("$base/v1/", "sk-test")
            assertEquals(listOf("one", "selected-model"), result.value)
        }
        assertEquals("GET", method)
        assertEquals("/v1/models", path)
        assertEquals("Bearer sk-test", auth)
    }

    @Test
    fun `429 is a named rate-limit failure that never exposes the provider body`() {
        withServer({ exchange ->
            respond(exchange, 429, """{"error":{"message":"prompt or transcript fragment"}}""")
        }) { base ->
            try {
                client.chat(base, "sk", "m", ChatPayload("s", "p"))
                throw AssertionError("expected a 429")
            } catch (expected: ProviderHttpException) {
                assertEquals(429, expected.code)
                assertEquals(ProviderFailureCode.HTTP_RATE_LIMITED, expected.failureCode)
                assertFalse(expected.message.orEmpty().contains("fragment"))
            }
        }
    }

    @Test
    fun `a cross-origin redirect is refused and the second server is never contacted`() {
        val secondHits = AtomicInteger()
        val second = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        second.createContext("/") { exchange -> secondHits.incrementAndGet(); respond(exchange, 200, "stolen") }
        second.start()
        try {
            withServer({ exchange ->
                exchange.responseHeaders.add("Location", "http://127.0.0.1:${second.address.port}/stolen")
                respond(exchange, 302, "")
            }) { base ->
                try {
                    client.chat(base, "sk", "m", ChatPayload("s", "p"))
                    throw AssertionError("a redirect must not be followed")
                } catch (expected: ProviderHttpException) {
                    assertEquals(302, expected.code)
                    assertEquals(ProviderFailureCode.REDIRECT_REFUSED, expected.failureCode)
                }
            }
        } finally {
            second.stop(0)
        }
        assertEquals(0, secondHits.get())
    }

    @Test
    fun `an inference failure is attempted once, never retried elsewhere`() {
        val hits = AtomicInteger()
        withServer({ exchange ->
            hits.incrementAndGet()
            respond(exchange, 500, """{"error":{"message":"do not retry"}}""")
        }) { base ->
            try {
                client.chat(base, "sk", "m", ChatPayload("s", "p"))
                throw AssertionError("expected a 500")
            } catch (expected: ProviderHttpException) {
                assertEquals(500, expected.code)
            }
        }
        assertEquals(1, hits.get())
    }

    @Test
    fun `a local request bypasses a configured system proxy`() {
        val original = ProxySelector.getDefault()
        val unreachable = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 1))
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = listOf(unreachable)
            override fun connectFailed(uri: URI?, socketAddress: java.net.SocketAddress?, failure: java.io.IOException?) = Unit
        })
        try {
            withServer({ exchange -> respond(exchange, 200, """{"choices":[{"message":{"content":"direct"}}]}""") })
            { base ->
                val result = client.chat(
                    "$base/v1", "", "m", ChatPayload("s", "p"),
                    providerClass = ProviderClass.LOCAL_SERVER
                )
                assertEquals("direct", result.value.text)
            }
        } finally {
            ProxySelector.setDefault(original)
        }
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun withServer(handler: (HttpExchange) -> Unit, block: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handler(exchange) }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }
}
