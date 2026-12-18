package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Consent is bound to the exact routing the reader was shown. A refresh or a settings change must never
 * turn a grant for one endpoint into permission for the next one.
 */
class ProviderConsentBasisTest {

    private val config = InMemoryProviderConfigStore()
    private val secrets = InMemoryProviderSecretStore()
    private val client = GatewayTestClient()
    private val gateway = ProviderGateway(config, secrets, clock = { 1_000L }, client = client)

    @Test
    fun `session consent is read from the gateway and dies with the routing`() {
        configureNetwork()
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "session-1"))

        gateway.grant(Role.NOTES, "session-1", 1_000L)
        assertTrue(gateway.hasSessionConsent(Role.NOTES, "session-1"))
        assertFalse("a different session has no consent", gateway.hasSessionConsent(Role.NOTES, "session-2"))
        assertFalse("consent for NOTES is not consent for CHAT", gateway.hasSessionConsent(Role.CHAT, "session-1"))

        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://other.example.test/v1", "model", "sk-test")
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "session-1"))
    }

    @Test
    fun `a preview cannot grant an endpoint that changed while the reader was deciding`() {
        configureNetwork()
        val request = gateway.consentRequest(Role.NOTES, 64_000L, "[prompt]")!!

        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://other.example.test/v1", "model", "sk-test")

        assertThrows(EgressNotPermittedException::class.java) {
            gateway.grant(request, "session-1")
        }
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "session-1"))
    }

    @Test
    fun `a preview cannot grant a rotated key or a changed model`() {
        configureNetwork()
        val rotatedKey = gateway.consentRequest(Role.NOTES, 64_000L, "[prompt]")!!
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-rotated")
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.grant(rotatedKey, "session-1")
        }

        val changedModel = gateway.consentRequest(Role.NOTES, 64_000L, "[prompt]")!!
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "other-model", "sk-rotated")
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.grant(changedModel, "session-1")
        }
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "session-1"))
    }

    @Test
    fun `a preview cannot grant after the role moved to another provider`() {
        configureNetwork()
        val request = gateway.consentRequest(Role.NOTES, 64_000L, "[prompt]")!!

        gateway.select(Role.NOTES, ProviderId("local-server"), Consent.NotRequired)

        assertThrows(EgressNotPermittedException::class.java) {
            gateway.grant(request, "session-1")
        }
        assertFalse(gateway.hasSessionConsent(Role.NOTES, "session-1"))
    }

    @Test
    fun `a consent preview carries the routing it described`() {
        configureNetwork()

        val request = gateway.consentRequest(Role.NOTES, 321L, "[prompt]")!!

        assertEquals(Role.NOTES, request.preview.role)
        assertEquals(ProviderId("openai-compatible"), request.preview.providerId)
        assertEquals(321L, request.preview.approxBytesOut)
        assertEquals("https://api.example.test/v1", request.endpoint)
        assertEquals("model", request.model)
    }

    @Test
    fun `deepgram asr consent is stored for the meeting`() {
        gateway.configure(Role.ASR, ProviderClass.DEEPGRAM, "https://api.deepgram.com", "nova-3", "key")
        val request = gateway.consentRequest(Role.ASR, 1_000L, "[live audio]")!!
        gateway.grant(request, "session-audio")
        assertTrue(gateway.hasSessionConsent(Role.ASR, "session-audio"))
    }

    @Test
    fun `consent requests exist only for a selected network provider`() {
        assertNull(gateway.consentRequest(Role.NOTES, 10L, "[prompt]"))
        gateway.configure(Role.NOTES, ProviderClass.LOCAL_SERVER, "https://192.168.1.10:8080/v1", "m", null)
        assertNull(gateway.consentRequest(Role.NOTES, 10L, "[prompt]"))
    }

    @Test
    fun `network consent for one session does not authorise an overlapping session`() = runBlocking {
        configureNetwork()
        gateway.grant(Role.NOTES, "session-1", 1_000L)

        gateway.chat(Role.NOTES, "session-1", "s", "p")
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-2", "s", "p") }
        }
        assertEquals(1, client.chatCalls)
    }

    private fun configureNetwork() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")
    }
}
