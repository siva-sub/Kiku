package com.kiku.pipeline.gateway

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An audit record describes the routing that actually happened, not the settings that exist when it finishes. */
class ProviderAuditTest {

    private val config = InMemoryProviderConfigStore()
    private val secrets = InMemoryProviderSecretStore()
    private val client = GatewayTestClient()
    private val gateway = ProviderGateway(config, secrets, clock = { 1_000L }, client = client)

    @Test
    fun `every egress has a unique event id and the endpoint it actually used`() = runBlocking {
        configureNetwork()
        gateway.select(Role.NOTES, networkId(), Consent.NotRequired)
        gateway.grant(Role.NOTES, "session-1", 1_000L)

        gateway.chat(Role.NOTES, "session-1", "s", "first")
        gateway.chat(Role.NOTES, "session-1", "s", "second")

        val records = gateway.auditRecordsFor("session-1")
        assertEquals(2, records.size)
        assertTrue(records.all { it.eventId.isNotBlank() })
        assertEquals(2, records.map { it.eventId }.distinct().size)
        assertTrue(records.all { it.endpoint == "https://api.example.test/v1" })
    }

    @Test
    fun `a 600 segment session keeps its whole audit through the gateway ring`() = runBlocking {
        configureNetwork()
        gateway.select(Role.NOTES, networkId(), Consent.NotRequired)
        gateway.grant(Role.NOTES, "meeting-a", 1_000L)
        var journal: String? = null
        repeat(600) { turn ->
            gateway.chat(Role.NOTES, "meeting-a", "s", "turn-$turn")
            journal = EgressAudit.merge(journal, gateway.auditRecordsFor("meeting-a"))
        }

        assertEquals(600, JsonParser.parseString(journal).asJsonArray.size())
        assertEquals("the gateway window stays bounded", 512, gateway.auditRecordsFor("meeting-a").size)
    }

    @Test
    fun `a failure and a success at the same clock tick stay distinct`() = runBlocking {
        configureNetwork()
        gateway.select(Role.NOTES, networkId(), Consent.NotRequired)
        gateway.grant(Role.NOTES, "meeting-a", 1_000L)
        client.fail = true
        expectProviderFailure { gateway.chat(Role.NOTES, "meeting-a", "s", "first") }
        client.fail = false
        gateway.chat(Role.NOTES, "meeting-a", "s", "second")

        val records = gateway.auditRecordsFor("meeting-a")
        assertEquals(2, records.size)
        assertEquals(42L, records.first().bytesOut)
        assertEquals(2, records.map { it.eventId }.distinct().size)
        assertEquals(1, records.map { it.atMs }.distinct().size)
    }

    @Test
    fun `consent and endpoint are frozen when the request is authorised`() = runBlocking {
        configureNetwork()
        gateway.select(Role.NOTES, networkId(), Consent.NotRequired)
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        client.duringCall = {
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://new.example.test/v1", "new-model", "sk-new")
        }

        gateway.chat(Role.NOTES, "session-1", "s", "p")

        val record = gateway.auditRecordsFor("session-1").single()
        assertTrue("the request was authorised by the old grant", record.consentedThisSession)
        assertEquals("https://api.example.test/v1", record.endpoint)
    }

    @Test
    fun `a failed call keeps attempted bytes and the frozen routing`() = runBlocking {
        configureNetwork()
        gateway.select(Role.NOTES, networkId(), Consent.NotRequired)
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        client.fail = true
        client.duringCall = {
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://new.example.test/v1", "new-model", "sk-new")
        }

        expectProviderFailure {
            gateway.chat(Role.NOTES, "session-1", "s", "p")
        }

        val record = gateway.auditRecordsFor("session-1").single()
        assertEquals(42L, record.bytesOut)
        assertTrue(record.consentedThisSession)
        assertEquals("https://api.example.test/v1", record.endpoint)
    }

    @Test
    fun `interleaved meetings keep separate audit histories`() = runBlocking {
        configureNetwork()
        gateway.select(Role.NOTES, networkId(), Consent.NotRequired)
        gateway.grant(Role.NOTES, "meeting-a", 1_000L)
        gateway.grant(Role.NOTES, "meeting-b", 1_000L)

        gateway.chat(Role.NOTES, "meeting-a", "s", "a1")
        gateway.chat(Role.NOTES, "meeting-b", "s", "b1")
        gateway.chat(Role.NOTES, "meeting-a", "s", "a2")

        val a = gateway.auditRecordsFor("meeting-a")
        val b = gateway.auditRecordsFor("meeting-b")
        assertEquals(2, a.size)
        assertEquals(1, b.size)
        assertTrue(a.all { it.sessionId == "meeting-a" })
        assertTrue(b.all { it.sessionId == "meeting-b" })
        assertTrue(a.map { it.eventId }.intersect(b.map { it.eventId }.toSet()).isEmpty())
    }

    @Test
    fun `the system recogniser handoff is audited without an invented network endpoint`() = runBlocking {
        val system = gateway.providers(Role.ASR).single { it.providerClass == ProviderClass.SYSTEM_RECOGNIZER }
        gateway.select(Role.ASR, system.id, Consent.NotRequired)

        gateway.authorise(Role.ASR, "session-1", 32_000L) { "recognizer result" }

        val record = gateway.auditRecordsFor("session-1").single()
        assertEquals(system.id, record.providerId)
        assertNull(record.endpoint)
        assertTrue(record.eventId.isNotBlank())
    }

    private suspend fun expectProviderFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: ProviderHttpException) {
            return
        }
        throw AssertionError("expected the provider call to fail")
    }

    private fun configureNetwork() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")
    }

    private fun networkId() = ProviderId("openai-compatible")
}
