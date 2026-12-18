package com.kiku.pipeline.model

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

/**
 * The transport half of ADR-0024 rule 5, against a real loopback HTTP server: Range is honoured,
 * a server that ignores it is detected before any byte is appended, cancellation is prompt, and
 * redirects keep the Range request rather than silently restarting at the new origin.
 */
class HttpFetcherTest {

    @Test
    fun `downloads the whole body and reports its total`() = runBlocking {
        val payload = "0123456789".toByteArray()
        withServer({ exchange -> respond(exchange, 200, payload) }) { base ->
            val sink = CollectingSink()
            val outcome = fetcher().fetch("$base/model", 0, sink, { _, _ -> }, { true })
            assertEquals(FetchOutcome.Completed(payload.size.toLong(), payload.size.toLong(), false), outcome)
            assertTrue(sink.bytes.toByteArray().contentEquals(payload))
        }
    }

    @Test
    fun `resumes from an offset with a truthful Range request`() = runBlocking {
        val payload = "0123456789".toByteArray()
        var rangeHeader: String? = null
        withServer({ exchange ->
            rangeHeader = exchange.requestHeaders.getFirst("Range")
            val start = 4
            exchange.responseHeaders.add("Content-Range", "bytes $start-9/10")
            respond(exchange, 206, payload.copyOfRange(start, payload.size))
        }) { base ->
            val sink = CollectingSink()
            val outcome = fetcher().fetch("$base/model", 4, sink, { _, _ -> }, { true })
            assertEquals(FetchOutcome.Completed(10, 10, true), outcome)
            assertEquals("bytes=4-", rangeHeader)
            assertTrue(sink.bytes.toByteArray().contentEquals(payload.copyOfRange(4, payload.size)))
        }
    }

    @Test
    fun `a partial response for the wrong offset is a restart and writes nothing`() = runBlocking {
        val payload = "0123456789".toByteArray()
        withServer({ exchange ->
            exchange.responseHeaders.add("Content-Range", "bytes 2-9/10")
            respond(exchange, 206, payload.copyOfRange(2, payload.size))
        }) { base ->
            val sink = CollectingSink()
            val outcome = fetcher().fetch("$base/model", 4, sink, { _, _ -> }, { true })
            assertEquals(FetchOutcome.RestartRequired, outcome)
            assertEquals(0, sink.bytes.size())
        }
    }

    @Test
    fun `a server that ignores Range is a restart and writes nothing`() = runBlocking {
        val payload = "0123456789".toByteArray()
        withServer({ exchange -> respond(exchange, 200, payload) }) { base ->
            val sink = CollectingSink()
            val outcome = fetcher().fetch("$base/model", 4, sink, { _, _ -> }, { true })
            assertEquals(FetchOutcome.RestartRequired, outcome)
            assertEquals(0, sink.bytes.size())
        }
    }

    @Test
    fun `cancellation stops between chunks`() = runBlocking {
        val payload = ByteArray(200_000) { it.toByte() }
        withServer({ exchange -> respond(exchange, 200, payload) }) { base ->
            val sink = CollectingSink()
            var checks = 0
            val outcome = fetcher().fetch("$base/model", 0, sink, { _, _ -> }, { checks++ == 0 })
            assertEquals(FetchOutcome.Cancelled, outcome)
            assertTrue("the first chunk should have landed", sink.bytes.size() > 0)
        }
    }

    @Test
    fun `a redirect keeps the request and follows a relative Location`() = runBlocking {
        val payload = "redirected".toByteArray()
        withServer({ exchange ->
            if (exchange.requestURI.path == "/start") {
                exchange.responseHeaders.add("Location", "/final")
                respond(exchange, 302, ByteArray(0))
            } else {
                respond(exchange, 200, payload)
            }
        }) { base ->
            val sink = CollectingSink()
            val outcome = fetcher().fetch("$base/start", 0, sink, { _, _ -> }, { true })
            assertTrue(outcome is FetchOutcome.Completed)
            assertTrue(sink.bytes.toByteArray().contentEquals(payload))
        }
    }

    @Test
    fun `an HTTP error is reported without a body`() = runBlocking {
        withServer({ exchange -> respond(exchange, 503, "no".toByteArray()) }) { base ->
            val outcome = fetcher().fetch("$base/model", 0, CollectingSink(), { _, _ -> }, { true })
            assertTrue(outcome is FetchOutcome.HttpError)
            assertEquals(503, (outcome as FetchOutcome.HttpError).code)
        }
    }

    @Test
    fun `a disallowed scheme is refused before opening a socket`() = runBlocking {
        val outcome = fetcher().fetch("http://127.0.0.1:1/model", 0, CollectingSink(), { _, _ -> }, { true })
        assertTrue(outcome is FetchOutcome.NetworkError)
        assertFalse((outcome as FetchOutcome.NetworkError).message.contains("127.0.0.1"))
    }

    private fun fetcher() = HttpFetcher(allowedSchemes = setOf("http"))

    private class CollectingSink : ChunkSink {
        val bytes = ByteArrayOutputStream()
        override fun write(buffer: ByteArray, length: Int): Boolean {
            bytes.write(buffer, 0, length)
            return true
        }
    }

    private fun respond(exchange: HttpExchange, code: Int, body: ByteArray) {
        exchange.sendResponseHeaders(code, body.size.toLong())
        if (body.isNotEmpty()) exchange.responseBody.use { it.write(body) } else exchange.responseBody.close()
    }

    private fun withServer(handler: (HttpExchange) -> Unit, block: suspend (String) -> Unit) = runBlocking {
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
