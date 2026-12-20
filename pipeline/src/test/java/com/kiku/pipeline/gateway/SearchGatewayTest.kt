package com.kiku.pipeline.gateway

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exercise the real HTTP adapter with an in-memory connection. Never contact either provider. */
class SearchGatewayTest {
    private val secrets = InMemoryProviderSecretStore()
    private val client = SearchClient()
    private var clock = 100L
    private val gateway = ProviderGateway(InMemoryProviderConfigStore(), secrets, { clock }, client)
    private val role = Role.SUGGESTIONS
    private val deepSeek = SearchProvider.DEEPSEEK
    private val context = SearchProvider.CONTEXT
    private val base = "https://api.deepseek.com"

    @Test
    fun `anonymous search needs on-device suggestions and its own per-session grant`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, base, "model", "notes-key")
        assertEquals(context, gateway.searchProvider())
        assertFalse(gateway.searchGranted("one", context))
        denied(context)
        assertThrows(EgressNotPermittedException::class.java) { gateway.grantSearch("one", deepSeek) }
        gateway.grantSearch("one", context)
        assertTrue(gateway.searchGranted("one", context))
        assertFalse(gateway.searchGranted("one", deepSeek))
        denied(context, "two")
        denied(deepSeek)
        assertTrue(client.requests.isEmpty())
        assertTrue(gateway.records().isEmpty())

        search(context)
        val request = client.requests.single()
        assertEquals("https://api.context.dev/v1/search", request.url.toString())
        assertEquals("POST", request.requestMethod)
        assertNull(request.getRequestProperty("Authorization"))
        assertNull(request.getRequestProperty("x-api-key"))
        assertEquals("""{"query":"private 茶"}""", request.body.toString("UTF-8"))
        assertAudit(request, "search-context")
    }

    @Test
    fun `only the ready canonical DeepSeek suggestions profile enables keyed search`() {
        listOf(base, "$base/v1/").forEach {
            configure(it)
            assertEquals(deepSeek, gateway.searchProvider())
            assertThrows(EgressNotPermittedException::class.java) { gateway.grantSearch("one", context) }
        }
        gateway.clearKey(role)
        assertNull(gateway.searchProvider())
        configure(base, "invalid\nheader")
        assertNull(gateway.searchProvider())
        listOf("$base.invalid/v1", "$base:8080/v1", "$base/proxy/v1", "$base/v2").forEach {
            configure(it)
            assertNull(gateway.searchProvider())
            assertThrows(EgressNotPermittedException::class.java) { gateway.grantSearch("one", deepSeek) }
        }
        gateway.configure(role, ProviderClass.LOCAL_SERVER, "https://127.0.0.1", "model", null)
        assertNull(gateway.searchProvider())
        assertThrows(EgressNotPermittedException::class.java) { gateway.grantSearch("one", context) }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `text permission and search permission never imply or revoke one another`() {
        configure()
        gateway.grant(role, "one", 100L)
        denied(deepSeek)
        gateway.grantSearch("one", deepSeek)
        gateway.revokeSearch("one")
        assertFalse(gateway.searchGranted("one", deepSeek))
        assertTrue(gateway.hasSessionConsent(role, "one"))
        denied(deepSeek)
        gateway.grantSearch("two", deepSeek)
        assertFalse(gateway.hasSessionConsent(role, "two"))
        gateway.revokeAll("one")
        assertTrue(search(deepSeek, "two").isEmpty())
        assertEquals(1, client.requests.size)
    }

    @Test
    fun `revoke all, AI off, reselection, profile edits and key changes retire search grants`() {
        gateway.grantSearch("one", context)
        gateway.revokeAll("one")
        denied(context)
        gateway.grantSearch("one", context)
        gateway.revokeAiConsent()
        denied(context)
        gateway.grantSearch("one", context)
        configure()
        gateway.select(role, ProviderDescriptors.ON_DEVICE, Consent.NotRequired)
        denied(context)
        configure()
        gateway.grantSearch("one", deepSeek)
        gateway.select(role, ProviderDescriptors.NETWORK, Consent.NotRequired)
        denied(deepSeek)
        gateway.grantSearch("one", deepSeek)
        configure()
        denied(deepSeek)
        gateway.grantSearch("one", deepSeek)
        secrets.put(ProviderProfileKey(role, ProviderClass.NETWORK, base), "rotated")
        denied(deepSeek)
        gateway.grantSearch("one", deepSeek)
        gateway.clearKey(role)
        denied(deepSeek)
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `DeepSeek sends only query and count and freezes a content-free byte audit`() {
        configure("$base/v1")
        gateway.grantSearch("one", deepSeek)
        client.response = """{"results":[{"title":"Tea","url":"https://example.org","summary":"source"}]}"""
        client.onRead = {
            clock = 135L
            gateway.configure(role, ProviderClass.ON_DEVICE, "", "", null)
        }
        assertEquals(listOf(SearchHit("Tea", "https://example.org", "source")), search(deepSeek))
        val request = client.requests.single()
        assertEquals("https://api.deepseek.com/v1/tools/search", request.url.toString())
        assertEquals("POST", request.requestMethod)
        assertEquals("Bearer configured-key", request.getRequestProperty("Authorization"))
        assertEquals("application/json", request.getRequestProperty("Content-Type"))
        assertEquals("""{"query":"private 茶","count":3}""", request.body.toString("UTF-8"))
        assertFalse(request.instanceFollowRedirects)
        assertFalse(request.useCaches)
        assertTrue(request.connectTimeout in 1..4_000)
        assertTrue(request.readTimeout in 1..4_000)
        assertAudit(request, "search-deepseek")
        assertEquals(35L, gateway.records().single().durationMs)
    }

    @Test
    fun `an already revoked grant cannot send a queued request even after regrant`() {
        gateway.grantSearch("one", context)
        client.onOpen = {
            gateway.revokeSearch("one")
            gateway.grantSearch("one", context)
        }
        denied(context)
        assertEquals(0, client.requests.single().body.size())
    }

    @Test
    fun `blank or oversized requests cannot leave or expose query text`() {
        gateway.grantSearch("one", context)
        for (query in listOf("   ", "private" + "茶".repeat(360), "private" + "\\".repeat(600))) {
            val failure = assertThrows(ProviderFailureException::class.java) { search(context, query = query) }
            assertFalse(failure.toString().contains("private"))
        }
        assertTrue(client.requests.isEmpty())
        assertTrue(gateway.records().isEmpty())
    }

    @Test
    fun `redirects, untrusted errors, malformed replies and large responses fail once and retain byte counts`() {
        configure()
        gateway.grantSearch("one", deepSeek)
        fun failure(code: ProviderFailureCode) {
            val error = assertThrows(ProviderFailureException::class.java) { search(deepSeek) }
            assertEquals(code, error.failureCode)
            assertFalse(error.stackTraceToString().contains("private"))
            assertAudit(client.requests.last(), "search-deepseek")
        }
        client.response = """{"error":{"message":"private"}}"""
        client.status = 302
        failure(ProviderFailureCode.REDIRECT_REFUSED)
        client.status = 200
        failure(ProviderFailureCode.PROTOCOL_INVALID)
        client.response = """{"results":[],"results":["private"]}"""
        failure(ProviderFailureCode.PROTOCOL_INVALID)
        client.response = "private".repeat(100_000)
        failure(ProviderFailureCode.RESPONSE_TOO_LARGE)
        client.onRead = { throw IOException("private") }
        failure(ProviderFailureCode.TRANSPORT_FAILED)
        assertEquals(5, client.requests.size)
        assertEquals(5, gateway.records().size)
    }

    @Test
    fun `cancellation disconnects a stalled request without losing the audit`() = runBlocking {
        gateway.grantSearch("one", context)
        val reading = CompletableDeferred<Unit>()
        client.onRead = {
            reading.complete(Unit)
            check(client.closed.await(5, TimeUnit.SECONDS))
            throw IOException("cancelled")
        }
        val job = launch { gateway.search("one", context, "private") }
        withTimeout(2_000) { reading.await(); job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertAudit(client.requests.single(), "search-context")
    }

    private fun assertAudit(request: SearchClient.Request, provider: String) {
        val record = gateway.auditRecordsFor("one").last()
        assertEquals(role, record.role)
        assertEquals(provider, record.providerId.value)
        assertEquals(request.url.toString(), record.endpoint)
        assertEquals(request.body.size().toLong(), record.bytesOut)
        assertEquals(clock, record.atMs)
        assertTrue(record.consentedThisSession)
        val journal = EgressAudit.merge(null, listOf(record))
        listOf("private", "configured-key", "source", "Tea", "example.org").forEach { assertFalse(it in journal) }
    }

    private fun configure(endpoint: String = base, key: String = "configured-key") =
        gateway.configure(role, ProviderClass.NETWORK, endpoint, "model", key)

    private fun search(provider: SearchProvider, sessionId: String = "one", query: String = "private 茶") =
        runBlocking { gateway.search(sessionId, provider, query) }

    private fun denied(provider: SearchProvider, sessionId: String = "one") {
        assertThrows(EgressNotPermittedException::class.java) { search(provider, sessionId) }
    }
}

internal class SearchClient : OpenAiCompatibleClient() {
    var response = """{"results":[]}"""
    var status = 200
    val requests = mutableListOf<Request>()
    val closed = CountDownLatch(1)
    var onRead: () -> Unit = {}
    var onOpen: () -> Unit = {}

    override fun networkConnection(target: URL): HttpURLConnection = Request(target).also {
        requests.add(it)
        onOpen()
    }

    inner class Request(target: URL) : HttpURLConnection(target) {
        val body = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() = closed.countDown()
        override fun getResponseCode() = status
        override fun getOutputStream() = body
        override fun getInputStream(): InputStream {
            onRead()
            return response.byteInputStream()
        }
    }
}
