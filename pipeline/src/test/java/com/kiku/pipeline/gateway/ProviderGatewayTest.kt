package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR-0022's locks: per-role selection, a fresh consent for every network session, no consent spill,
 * no fallback after failure, and a local server that exists only after an explicit endpoint opt-in.
 */
class ProviderGatewayTest {

    private val config = InMemoryProviderConfigStore()
    private val secrets = InMemoryProviderSecretStore()
    private val client = GatewayTestClient()
    private val gateway = ProviderGateway(config, secrets, clock = { 1_000L }, client = client)

    @Test
    fun `every role defaults to on-device`() {
        Role.entries.forEach { role ->
            assertEquals(ProviderClass.ON_DEVICE, gateway.selected(role).providerClass)
            assertNull(gateway.consentNeeded(role))
        }
    }

    @Test
    fun `network exists for ASR and the three text roles but not embeddings`() {
        assertTrue(gateway.providers(Role.ASR).any { it.providerClass == ProviderClass.NETWORK })
        assertTrue(gateway.providers(Role.NOTES).any { it.providerClass == ProviderClass.NETWORK })
        assertTrue(gateway.providers(Role.CHAT).any { it.providerClass == ProviderClass.NETWORK })
        assertTrue(gateway.providers(Role.SUGGESTIONS).any { it.providerClass == ProviderClass.NETWORK })
        assertFalse(gateway.providers(Role.EMBEDDINGS).any { it.providerClass == ProviderClass.NETWORK })
        assertTrue(gateway.providers(Role.SUGGESTIONS).any { it.providerClass == ProviderClass.LOCAL_SERVER })
        assertTrue(gateway.providers(Role.EMBEDDINGS).any { it.providerClass == ProviderClass.LOCAL_SERVER })
    }

    @Test
    fun `a missing key preserves the network selection and reports not-ready`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", null)

        assertEquals(ProviderClass.NETWORK, gateway.selected(Role.NOTES).providerClass)
        val readiness = gateway.readiness(Role.NOTES)
        assertTrue(readiness is ProviderReadiness.NotReady)
        assertEquals(ProviderFailureCode.KEY_MISSING, (readiness as ProviderReadiness.NotReady).code)
        assertThrows(ProviderNotReadyException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `network egress needs a consent for the current session`() = runBlocking {
        configureNetwork(Role.NOTES)
        assertEquals(64_000L, gateway.consentNeeded(Role.NOTES)?.approxBytesOut)
        assertEquals(321L, gateway.consentNeeded(Role.NOTES, 321L, "[prompt]")?.approxBytesOut)

        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "system", "prompt") }
        }
        assertEquals("no socket before consent", 0, client.chatCalls)
        assertTrue(gateway.auditRecords().isEmpty())

        gateway.grant(Role.NOTES, "session-1", 1_000L)
        val answer = gateway.chat(Role.NOTES, "session-1", "system", "prompt")
        assertEquals("answer", answer.text)
        assertEquals(1, client.chatCalls)
        val record = gateway.auditRecords().single()
        assertTrue(record.consentedThisSession)
        assertEquals(Role.NOTES, record.role)
        assertEquals("session-1", record.sessionId)
        assertEquals(1, gateway.auditRecordsFor("session-1").size)
        assertTrue(gateway.auditRecordsFor("session-2").isEmpty())

        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-2", "system", "prompt") }
        }
        assertEquals("a new session must ask again", 1, client.chatCalls)
    }

    @Test
    fun `manual chat is a distinct network role with its own consent`() = runBlocking {
        configureNetwork(Role.CHAT)
        gateway.grant(Role.CHAT, "conversation-1", 1_000L)

        val answer = gateway.chat(Role.CHAT, "conversation-1", "system", "question")

        assertEquals("answer", answer.text)
        assertEquals(Role.CHAT, gateway.auditRecordsFor("conversation-1").single().role)
        assertFalse(gateway.hasSessionConsent(Role.SUGGESTIONS, "conversation-1"))
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "conversation-1"))
    }

    @Test
    fun `each text task needs its own grant, scoped to a single meeting and profile`() = runBlocking {
        val roles = listOf(Role.NOTES, Role.CHAT, Role.SUGGESTIONS)
        roles.forEach { role ->
            configureNetwork(role)
            val preview = requireNotNull(gateway.consentRequest(role, 500, "[excerpts]"))
            assertThrows(EgressNotPermittedException::class.java) {
                runBlocking { gateway.chat(role, "meeting", "system", "excerpt") }
            }
            gateway.grant(preview, "meeting")
            gateway.chat(role, "meeting", "system", "excerpt")
            assertFalse(gateway.hasSessionConsent(role, "other"))
        }
        assertEquals(roles, gateway.auditRecordsFor("meeting").map { it.role })
        assertTrue(gateway.auditRecords().all { it.consentedThisSession && it.bytesOut > 0 })
        assertEquals(0, client.transcribeCalls)
        configureNetwork(Role.SUGGESTIONS)
        assertFalse(gateway.hasSessionConsent(Role.SUGGESTIONS, "meeting"))
        assertTrue(gateway.hasSessionConsent(Role.NOTES, "meeting"))
    }

    @Test
    fun `AI shutdown revokes all text grants without interrupting speech recognition`() {
        val roles = listOf(Role.NOTES, Role.CHAT, Role.SUGGESTIONS, Role.ASR)
        roles.forEach { role ->
            configureNetwork(role)
            gateway.grant(role, "meeting", 1_000L)
            gateway.grant(role, "prior", 1_000L)
        }
        gateway.revokeAiConsent()
        roles.forEach { role ->
            assertEquals(role == Role.ASR, gateway.hasSessionConsent(role, "meeting"))
            assertEquals(role == Role.ASR, gateway.hasSessionConsent(role, "prior"))
        }
    }

    @Test
    fun `unsupported network classes are refused before configuration mutates anything`() {
        val role = Role.EMBEDDINGS
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(role, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")
        }
        assertEquals(ProviderClass.ON_DEVICE, gateway.selected(role).providerClass)
        assertNull(gateway.profile(role, ProviderClass.NETWORK))
        listOf(Role.NOTES, Role.SUGGESTIONS).forEach { textRole ->
            assertThrows(EgressNotPermittedException::class.java) {
                gateway.configure(textRole, ProviderClass.NETWORK, "http://api.example.test/v1", "m", "sk")
            }
            assertNull(gateway.profile(textRole, ProviderClass.NETWORK))
        }
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.NOTES, ProviderClass.SYSTEM_RECOGNIZER, "", "", null)
        }
    }

    @Test
    fun `revoking a session blocks every later request`() = runBlocking {
        configureNetwork(Role.NOTES)
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        gateway.chat(Role.NOTES, "session-1", "s", "p")
        gateway.revokeAll("session-1")
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
        assertEquals(1, client.chatCalls)
    }

    @Test
    fun `consent for ASR does not authorise NOTES`() = runBlocking {
        configureNetwork(Role.ASR)
        gateway.grant(Role.ASR, "session-1", 1_000L)
        gateway.transcribe(Role.ASR, "session-1", ByteArray(8) { 1 })

        configureNetwork(Role.NOTES)
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
        assertEquals(1, client.transcribeCalls)
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `a failed egress is audited and is not retried on another host`() = runBlocking {
        configureNetwork(Role.NOTES)
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        client.fail = true
        assertThrows(ProviderHttpException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
        val record = gateway.auditRecords().single()
        assertEquals(Role.NOTES, record.role)
        assertEquals("attempted bytes are recorded, not zero", 42L, record.bytesOut)
        assertEquals("session-1", record.sessionId)
        assertEquals(ProviderClass.NETWORK, gateway.selected(Role.NOTES).providerClass)
        assertEquals("the failed request is the only attempt", 1, client.chatCalls)
    }

    @Test
    fun `local server requires an explicit endpoint and needs no session consent`(): Unit = runBlocking {
        gateway.select(Role.SUGGESTIONS, ProviderId("local-server"), Consent.NotRequired)
        assertThrows(ProviderNotReadyException::class.java) {
            runBlocking { gateway.chat(Role.SUGGESTIONS, "session-1", "s", "p") }
        }

        gateway.configure(
            Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER, "http://192.168.1.10:8080/v1", "m", null,
            allowInsecureLocal = true
        )
        val answer = gateway.chat(Role.SUGGESTIONS, "session-1", "s", "p")
        assertEquals("answer", answer.text)
        assertFalse(gateway.auditRecords().single().consentedThisSession)
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(
                Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER, "http://example.com/v1", "m", null,
                allowInsecureLocal = true
            )
        }
    }

    @Test
    fun `cleartext local is not permitted without the per-profile opt-in`() {
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER, "http://192.168.1.10:8080/v1", "m", null)
        }
        assertNull(gateway.profile(Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER))
        assertEquals(ProviderClass.ON_DEVICE, gateway.selected(Role.SUGGESTIONS).providerClass)
    }

    @Test
    fun `changing the endpoint or selection revokes a prior grant`(): Unit = runBlocking {
        configureNetwork(Role.NOTES)
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        gateway.chat(Role.NOTES, "session-1", "s", "p")

        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://other.example.test/v1", "model", "sk-test")
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }

        gateway.grant(Role.NOTES, "session-1", 2_000L)
        gateway.chat(Role.NOTES, "session-1", "s", "p")
        gateway.select(Role.NOTES, ProviderId("on-device"), Consent.NotRequired)
        gateway.select(Role.NOTES, ProviderId("openai-compatible"), Consent.NotRequired)
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
    }

    @Test
    fun `clearing a key disables an already selected network provider`() = runBlocking {
        configureNetwork(Role.NOTES)
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        gateway.clearKey(Role.NOTES)
        assertThrows(ProviderNotReadyException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `authorise records its advertised byte estimate`() = runBlocking {
        gateway.configure(
            Role.EMBEDDINGS, ProviderClass.LOCAL_SERVER, "http://10.0.0.2:8080/v1", "m", null,
            allowInsecureLocal = true
        )
        val vectors = gateway.authorise(Role.EMBEDDINGS, "session-1", 1234L) { listOf(listOf(0.5f)) }
        assertEquals(1, vectors.size)
        assertEquals(1234L, gateway.auditRecords().single().bytesOut)
    }

    private fun configureNetwork(role: Role) {
        gateway.configure(role, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")
    }
}
