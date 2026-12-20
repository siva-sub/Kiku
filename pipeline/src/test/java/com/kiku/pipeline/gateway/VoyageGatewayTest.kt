package com.kiku.pipeline.gateway

import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/** Actual wire and gateway with an in-memory HTTP connection. No provider or secret store access. */
class VoyageGatewayTest {
    private val client = SearchClient()
    private val config = InMemoryProviderConfigStore()
    private val gateway = ProviderGateway(config, NoProviderSecrets, { 50L }, client)
    private val one = "meeting"
    private val api = "https://api.voyageai.com/v1"

    @Test
    fun `an injected client without a transport override must never inherit a real connection`() {
        val incomplete = object : OpenAiCompatibleClient() {
            fun open() = networkConnection(URI("https://example.invalid").toURL())
        }
        assertThrows(IllegalStateException::class.java) { incomplete.open() }
    }

    @Test
    fun `index permission never grants queries or ranking and cannot survive a restart`() {
        denied { embed(documents = true) }
        denied { rerank() }
        gateway.grantVoyage(one, "fixture", documents = true, rerank = false)
        assertTrue(gateway.voyageGranted(one, documents = true))
        assertFalse(gateway.voyageGranted(one, documents = false))
        assertFalse(gateway.voyageRerankGranted(one))
        assertFalse(ProviderGateway(config, NoProviderSecrets).voyageGranted(one, documents = true))
        assertEquals(ProviderClass.ON_DEVICE, gateway.selected(Role.EMBEDDINGS).providerClass)
        assertFalse(gateway.providers(Role.EMBEDDINGS).any { it.providerClass == ProviderClass.NETWORK })
        denied { embed(documents = true, session = "other") }
        denied { embed() }
        denied { rerank() }
        assertTrue(client.requests.isEmpty())
        assertTrue(gateway.records().isEmpty())
    }

    @Test
    fun `invalid keys scope combinations and session identifiers do not enable egress`() {
        for (key in listOf("", " ", "bad\nheader", "a".repeat(4097))) {
            denied { gateway.grantVoyage(one, key, documents = false, rerank = true) }
        }
        denied { gateway.grantVoyage(" ", "fixture", documents = false, rerank = true) }
        denied { gateway.grantVoyage(one, "fixture", documents = true, rerank = true) }
        denied { embed() }
        denied { rerank() }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `query and optional rerank are independent of folders settings and other sessions`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = false)
        assertTrue(gateway.voyageGranted(one, documents = false))
        assertFalse(gateway.voyageGranted(one, documents = true))
        assertFalse(gateway.voyageRerankGranted(one))
        denied { rerank() }
        denied { embed(documents = true) }
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        assertTrue(gateway.voyageRerankGranted(one))
        denied { rerank(session = "other") }
        gateway.grantVoyage("folder", "other", documents = true, rerank = false)
        gateway.revokeVoyage(one)
        denied { embed() }
        denied { rerank() }
        assertTrue(gateway.voyageGranted("folder", documents = true))
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        gateway.revokeAll(one)
        denied { rerank() }
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        gateway.revokeAiConsent()
        assertFalse(gateway.voyageGranted("folder", documents = true))
        assertFalse(gateway.voyageRerankGranted(one))
        denied { embed() }
        assertTrue(client.requests.isEmpty())
    }

    @Test
    fun `documents return in input order and a single chunk is never mistaken for a query`() {
        gateway.grantVoyage(one, "fixture", documents = true, rerank = false)
        client.response = vectors(1, 0)
        val result = embed(listOf("private 茶", "second"), documents = true)
        assertEquals(listOf(1f, 2f), result.map { it.first() })
        assertTrue(result.all { it.size == 512 })
        assertEmbeddingWire("document", listOf("private 茶", "second"))
        client.response = vectors(0)
        embed(documents = true)
        assertEmbeddingWire("document", listOf("private 茶"))
    }

    @Test
    fun `query alone uses the fixed embedding contract and content-free audit`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = false)
        client.response = vectors(0)
        assertEquals(512, embed().single().size)
        assertEmbeddingWire("query", listOf("private 茶"))
    }

    @Test
    fun `rerank needs no embedding cache and returns only a permutation of input positions`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        client.response = ranking
        assertEquals(listOf(1, 0), rerank())
        val request = client.requests.single()
        val json = JsonParser.parseString(request.body.toString("UTF-8")).asJsonObject
        assertEquals(setOf("model", "query", "documents", "return_documents", "top_k"), json.keySet())
        assertEquals("rerank-2.5-lite", json["model"].asString)
        assertEquals("private 茶", json["query"].asString)
        assertEquals(listOf("first", "second"), json["documents"].asJsonArray.map { it.asString })
        assertFalse(json["return_documents"].asBoolean)
        assertEquals(2, json["top_k"].asInt)
        assertAudit("rerank", "voyage-rerank")
    }

    @Test
    fun `blank oversized and multi-query payloads are rejected before any socket`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        refused { embed(listOf("one", "two")) }
        refused { embed(listOf("a".repeat(1025))) }
        refused { rerank(query = "\t") }
        refused { rerank(query = "a".repeat(1025)) }
        refused { rerank(documents = emptyList()) }
        refused { rerank(documents = List(13) { "a" }) }
        refused { rerank(documents = listOf("a".repeat(2501))) }
        gateway.grantVoyage(one, "fixture", documents = true, rerank = false)
        refused { embed(emptyList(), true) }
        refused { embed(listOf("a", ""), true) }
        refused { embed(listOf("a".repeat(8193)), true) }
        refused { embed(List(17) { "a" }, true) }
        refused { embed(List(16) { "茶".repeat(8192) }, true) }
        assertTrue(client.requests.isEmpty())
        assertTrue(gateway.records().isEmpty())
    }

    @Test
    fun `invalid scores indices or malformed replies never replace evidence or enter failures`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        listOf(
            "private", """{"error":"private"}""", ranking.replace("0.25", "1e999"),
            ranking.replace("0.25", "\"private\""), ranking.replace("0.25", "2"),
            ranking.replace("1,", "1.1,"), ranking.replace("1,", "0,"), ranking.replace("1,", "2,"),
            ranking.replace("\"data\":", "\"data\":[],\"data\":"), """{"data":[]}"""
        ).forEach { reply ->
            client.response = reply
            failure(ProviderFailureCode.PROTOCOL_INVALID) { rerank() }
            assertAudit("rerank", "voyage-rerank")
        }
    }

    @Test
    fun `missing wrong sized and nonfinite vectors cannot poison the cache`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = false)
        listOf(
            vectors(1), vectors(0, 0), vectors(0).replaceFirst("1.0", "1e999"),
            vectors(0).replaceFirst("1.0", "\"private\""), vectors(0).replaceFirst("1.0,", ""),
            vectors(0).replace("1.0", "0.0"), """{"data":[{"embedding":[1]}]}"""
        ).forEach { reply ->
            client.response = reply
            failure(ProviderFailureCode.PROTOCOL_INVALID) { embed() }
            assertAudit("embeddings", "voyage-query")
        }
    }

    @Test
    fun `HTTP and IO failures and oversized replies are audited once without retry or sensitive details`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        client.status = 307
        failure(ProviderFailureCode.REDIRECT_REFUSED) { rerank() }
        client.status = 200
        client.response = "private".repeat(100_000)
        failure(ProviderFailureCode.RESPONSE_TOO_LARGE) { rerank() }
        client.onRead = { throw IOException("private fixture") }
        failure(ProviderFailureCode.TRANSPORT_FAILED) { rerank() }
        assertEquals(3, client.requests.size)
        assertEquals(3, gateway.records().size)
        assertAudit("rerank", "voyage-rerank")
    }

    @Test
    fun `revocation then reapproval cannot revive a previously queued upload`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        client.onOpen = {
            gateway.revokeVoyage(one)
            gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        }
        denied { rerank() }
        assertEquals(0, client.requests.single().body.size())
    }

    @Test
    fun `revocation disconnects and discards an in-flight reply`() {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        client.response = ranking
        client.onRead = {
            gateway.revokeVoyage(one)
            assertEquals(0L, client.closed.count)
        }
        denied { rerank() }
        assertAudit("rerank", "voyage-rerank")
    }

    @Test
    fun `cancellation disconnects a stalled request without losing its byte audit`() = runBlocking {
        gateway.grantVoyage(one, "fixture", documents = false, rerank = true)
        val reading = CompletableDeferred<Unit>()
        client.onRead = {
            reading.complete(Unit)
            check(client.closed.await(5, TimeUnit.SECONDS))
            throw IOException("private")
        }
        val job = launch { gateway.voyageRerank(one, "private 茶", listOf("first", "second")) }
        withTimeout(2_000) { reading.await(); job.cancelAndJoin() }
        assertTrue(job.isCancelled)
        assertAudit("rerank", "voyage-rerank")
    }

    private fun assertEmbeddingWire(inputType: String, input: List<String>) {
        val json = JsonParser.parseString(client.requests.last().body.toString("UTF-8")).asJsonObject
        assertEquals(setOf("model", "input_type", "input", "output_dimension", "output_dtype"), json.keySet())
        assertEquals("voyage-4-lite", json["model"].asString)
        assertEquals(inputType, json["input_type"].asString)
        assertEquals(input, json["input"].asJsonArray.map { it.asString })
        assertEquals(512, json["output_dimension"].asInt)
        assertEquals("float", json["output_dtype"].asString)
        assertAudit("embeddings", if (inputType == "query") "voyage-query" else "voyage-index")
    }

    private fun assertAudit(path: String, provider: String) {
        val request = client.requests.last()
        assertEquals("POST", request.requestMethod)
        assertEquals("$api/$path", request.url.toString())
        assertEquals("Bearer fixture", request.getRequestProperty("Authorization"))
        assertEquals("application/json", request.getRequestProperty("Content-Type"))
        assertFalse(request.instanceFollowRedirects)
        assertFalse(request.useCaches)
        assertTrue(request.connectTimeout in 1..4_000)
        assertTrue(request.readTimeout in 1..4_000)
        val audit = gateway.auditRecordsFor(one).last()
        assertEquals(Role.EMBEDDINGS, audit.role)
        assertEquals(provider, audit.providerId.value)
        assertEquals(request.url.toString(), audit.endpoint)
        assertEquals(request.body.size().toLong(), audit.bytesOut)
        assertTrue(audit.consentedThisSession)
        val journal = EgressAudit.merge(null, listOf(audit))
        listOf("fixture", "private", "second").forEach { assertFalse(it in journal) }
    }

    private fun embed(
        texts: List<String> = listOf("private 茶"), documents: Boolean = false, session: String = one
    ) = runBlocking { gateway.voyageEmbed(session, texts, documents) }

    private fun rerank(
        query: String = "private 茶", documents: List<String> = listOf("first", "second"), session: String = one
    ) = runBlocking { gateway.voyageRerank(session, query, documents) }

    private fun vectors(vararg positions: Int): String = positions.joinToString(",", """{"data":[""", "]}") { index ->
        val vector = List(512) { (index + 1).toFloat() }
        """{"index":$index,"embedding":$vector}"""
    }

    private val ranking = """{"data":[{"index":1,"relevance_score":0.8},{"index":0,"relevance_score":0.25}]}"""

    private fun denied(action: () -> Unit) {
        assertThrows(EgressNotPermittedException::class.java) { action() }
    }

    private fun refused(action: () -> Unit) {
        assertThrows(ProviderFailureException::class.java) { action() }
    }

    private fun failure(code: ProviderFailureCode, action: () -> Unit) {
        val error = assertThrows(ProviderFailureException::class.java) { action() }
        assertEquals(code, error.failureCode)
        assertFalse(error.stackTraceToString().contains("private"))
        assertFalse(error.stackTraceToString().contains("fixture"))
    }
}
