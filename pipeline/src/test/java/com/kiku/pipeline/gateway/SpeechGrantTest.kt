package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechGrantTest {
    private val config = InMemoryProviderConfigStore()
    private val secrets = InMemoryProviderSecretStore()
    private val client = GatewayTestClient()
    private val gateway = ProviderGateway(config, secrets, client = client)
    private val provider = ProviderClass.DEEPGRAM
    private val endpoint = "https://api.deepgram.com"

    @Test
    fun `a stream stays bound to its original grant through revocation and regrant`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture", diarize = true)
        assertThrows(EgressNotPermittedException::class.java) { gateway.streamingGrant("meeting", provider) }
        gateway.grant(Role.ASR, "meeting", 0L)
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.streamingGrant("meeting", ProviderClass.ELEVENLABS)
        }
        val grant = gateway.streamingGrant("meeting", provider)
        assertEquals(EgressCredential(provider, endpoint, "nova-3", "fixture", true), grant.credential)
        assertTrue(grant.send(80) { true })
        gateway.revokeAll("meeting")
        gateway.grant(Role.ASR, "meeting", 0L)
        assertThrows(EgressNotPermittedException::class.java) { grant.send(50) { error("stale session") } }
        val fresh = gateway.streamingGrant("meeting", provider)
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "rotated")
        gateway.grant(Role.ASR, "meeting", 0L)
        assertThrows(EgressNotPermittedException::class.java) { fresh.send(10) { error("stale key") } }
        gateway.select(Role.ASR, ProviderId("on-device"), Consent.NotRequired)
        grant.close()
        fresh.close()
        assertEquals(listOf(80L, 0L), gateway.records().map { it.bytesOut })
        assertTrue(gateway.records().all { it.endpoint == endpoint && it.consentedThisSession })
    }

    @Test
    fun `no pre-recorded or live request before consent for this session`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture")
        gateway.grant(Role.ASR, "first", 0L)
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.transcribe(Role.ASR, "second", byteArrayOf(1, 2)) }
        }
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.authorise(Role.ASR, "second", 100) { error("unconsented") } }
        }
        assertEquals(0, client.transcribeCalls)
        assertTrue(gateway.records().isEmpty())
    }

    @Test
    fun `an unready selection yields no stream credential or probe`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", null)
        assertNull(gateway.streamingCredential(Role.ASR))
        assertThrows(ProviderNotReadyException::class.java) { runBlocking { gateway.checkConnection(Role.ASR) } }
        assertEquals(0, client.modelCalls)
    }

    @Test
    fun `a new speaker setting invalidates even an unanswered preview`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture")
        val preview = requireNotNull(gateway.consentRequest(Role.ASR, 500, "[audio]"))
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", null, diarize = true)
        assertThrows(EgressNotPermittedException::class.java) { gateway.grant(preview, "file") }
        assertFalse(gateway.hasSessionConsent(Role.ASR, "file"))
    }

    @Test
    fun `select with consent and authorise use the same audited route`() = runBlocking {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture")
        gateway.select(Role.ASR, ProviderId("deepgram"), Consent.Granted("meeting", 0L))
        assertTrue(gateway.hasSessionConsent(Role.ASR, "meeting"))
        assertEquals(42, gateway.authorise(Role.ASR, "meeting", 12) { 42 })
        val record = gateway.records().single()
        assertTrue(record.consentedThisSession)
        assertEquals(12L, record.bytesOut)
        assertEquals(endpoint, record.endpoint)
    }

    @Test
    fun `rotated and missing keys cannot use an earlier grant`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture")
        gateway.grant(Role.ASR, "file", 0L)
        secrets.put(ProviderProfileKey(Role.ASR, provider, endpoint), "rotated")
        assertFalse(gateway.hasSessionConsent(Role.ASR, "file"))
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.transcribe(Role.ASR, "file", byteArrayOf(1)) }
        }
        assertEquals(0, client.transcribeCalls)
    }

    @Test
    fun `a switched provider cannot send the next approved file chunk to the LAN`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture")
        gateway.grant(Role.ASR, "file", 0L)
        gateway.configure(Role.ASR, ProviderClass.LOCAL_SERVER, "https://192.168.1.20/v1", "model", null)
        val error = assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.transcribe(Role.ASR, "file", byteArrayOf(1), expectedProvider = provider) }
        }
        assertEquals(ProviderFailureCode.ROUTING_CHANGED, error.failureCode)
        assertEquals(0, client.transcribeCalls)
        assertTrue(gateway.records().isEmpty())
    }

    @Test
    fun `an ASR request cannot override the consented model`() {
        gateway.configure(Role.ASR, provider, endpoint, "nova-3", "fixture")
        gateway.grant(Role.ASR, "file", 0L)
        assertThrows(EgressNotPermittedException::class.java) {
            runBlocking { gateway.transcribe(Role.ASR, "file", byteArrayOf(1), model = "different") }
        }
        assertEquals(0, client.transcribeCalls)
    }
}
