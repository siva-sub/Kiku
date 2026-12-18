package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A connection check is explicit, generic, routed through the gateway, and honest about what it proved. */
class ProviderConnectionCheckTest {

    private val config = InMemoryProviderConfigStore()
    private val secrets = InMemoryProviderSecretStore()
    private val client = GatewayTestClient()
    private val gateway = ProviderGateway(config, secrets, clock = { 1_000L }, client = client)

    @Test
    fun `reachability and inference are reported separately without session consent`() = runBlocking {
        configureNetwork(Role.NOTES)

        val result = gateway.checkConnection(Role.NOTES)

        assertEquals(ProviderProbeOutcome.Verified, result.reachability)
        assertEquals(ProviderProbeOutcome.Verified, result.inference)
        assertEquals(true, result.modelListed)
        assertEquals("model", result.model)
        assertEquals("sk-test", client.lastApiKey)
        assertEquals("Reply with the single word OK.", client.lastPrompt)
        assertEquals(1, client.modelCalls)
        assertEquals(1, client.chatCalls)
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "session-1"))
        assertEquals("no meeting session is invented", 0, gateway.auditRecordsFor("session-1").size)
        val audit = gateway.diagnosticAuditRecords().single()
        assertNull(audit.sessionId)
        assertEquals(Role.NOTES, audit.role)
        assertEquals("https://api.example.test/v1", audit.endpoint)
        assertEquals(audit, result.audit)
        assertTrue(audit.eventId.isNotBlank())
    }

    @Test
    fun `ASR reports reachability only because a text-only inference check would be dishonest`() = runBlocking {
        configureNetwork(Role.ASR)
        client.modelsUnsupported = true

        val result = gateway.checkConnection(Role.ASR)

        assertEquals(ProviderProbeOutcome.Unsupported, result.reachability)
        assertEquals(ProviderProbeOutcome.NotRun, result.inference)
        assertEquals(1, client.modelCalls)
        assertEquals(0, client.transcribeCalls)
    }

    @Test
    fun `a 401 proves nothing about inference and stops the probe`() = runBlocking {
        configureNetwork(Role.NOTES)
        client.fail = true

        val result = gateway.checkConnection(Role.NOTES)

        val reachability = result.reachability as ProviderProbeOutcome.Failed
        assertEquals(ProviderFailureCode.HTTP_UNAUTHORIZED, reachability.code)
        assertEquals(401, reachability.httpStatus)
        assertEquals(ProviderProbeOutcome.NotRun, result.inference)
        assertEquals(0, client.chatCalls)
        assertEquals(1, gateway.diagnosticAuditRecords().size)
    }

    @Test
    fun `an on-device role makes no request and says the check does not apply`() = runBlocking {
        val result = gateway.checkConnection(Role.CHAT)

        assertEquals(ProviderProbeOutcome.NotApplicable, result.reachability)
        assertEquals(ProviderProbeOutcome.NotApplicable, result.inference)
        assertNull(result.audit)
        assertEquals(0, client.modelCalls)
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `a not-ready provider is refused before any socket`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", null)

        assertThrows(ProviderNotReadyException::class.java) {
            runBlocking { gateway.checkConnection(Role.NOTES) }
        }
        assertEquals(0, client.modelCalls)
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `the routed profile is frozen for the whole check`() = runBlocking {
        configureNetwork(Role.NOTES)
        client.duringCall = {
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://new.example.test/v1", "new", "sk-new")
        }

        val result = gateway.checkConnection(Role.NOTES)

        assertEquals("https://api.example.test/v1", result.endpoint)
        assertEquals("https://api.example.test/v1", result.audit?.endpoint)
        assertEquals("sk-test", client.lastApiKey)
    }

    private fun configureNetwork(role: Role) {
        gateway.configure(role, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")
    }
}
