package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A class selection is user intent: it survives a missing key as NotReady, and switching classes never
 * discards the other endpoint. A credential belongs to one exact endpoint/profile and is never inherited
 * by a different host. A failed save leaves the previous durable profile untouched.
 */
class ProviderProfileTest {

    private val config = InMemoryProviderConfigStore()
    private val secrets = InMemoryProviderSecretStore()
    private val client = GatewayTestClient()
    private val gateway = ProviderGateway(config, secrets, clock = { 1_000L }, client = client)

    @Test
    fun `switching classes preserves both endpoint profiles and their keys`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "cloud-model", "sk-cloud")
        gateway.configure(
            Role.NOTES, ProviderClass.LOCAL_SERVER, "http://192.168.1.20:8080/v1", "lan-model", null,
            allowInsecureLocal = true
        )

        val network = gateway.profile(Role.NOTES, ProviderClass.NETWORK)
        val local = gateway.profile(Role.NOTES, ProviderClass.LOCAL_SERVER)
        assertEquals("https://api.example.test/v1", network?.endpoint)
        assertEquals("cloud-model", network?.model)
        assertEquals("http://192.168.1.20:8080/v1", local?.endpoint)
        assertEquals("lan-model", local?.model)
        assertTrue(local?.allowInsecureLocal == true)
        assertEquals(ProviderClass.LOCAL_SERVER, gateway.selected(Role.NOTES).providerClass)
        assertFalse("the network key is not attached to the local profile", gateway.hasKey(Role.NOTES))

        gateway.select(Role.NOTES, ProviderId("openai-compatible"), Consent.NotRequired)
        assertEquals("cloud-model", gateway.model(Role.NOTES))
        assertTrue(gateway.hasKey(Role.NOTES))
    }

    @Test
    fun `a host change never reuses the previous host key`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://a.example.test/v1", "model", "sk-a")
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://b.example.test/v1", "model", null)

        val readiness = gateway.readiness(Role.NOTES) as ProviderReadiness.NotReady
        assertEquals(ProviderFailureCode.KEY_MISSING, readiness.code)
        assertNull(secrets.get(ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://b.example.test/v1")))
        assertNull("the old host key was discarded", secrets.get(
            ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://a.example.test/v1")
        ))
        assertThrows(ProviderNotReadyException::class.java) {
            runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        }
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `scheme and port are part of the credential identity`() {
        val https = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://host.example.test:8443/v1")
        val http = ProviderProfileKey(Role.NOTES, ProviderClass.LOCAL_SERVER, "http://host.example.test:8443/v1")
        val otherPort = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, "https://host.example.test:9443/v1")

        assertFalse(https == http)
        assertFalse(https.secretName == otherPort.secretName)
        assertFalse(https.secretName.contains("host.example.test"))
    }

    @Test
    fun `a failed save leaves the working profile and selection untouched`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")

        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://user:pass@evil.test", "other", "sk-other")
        }
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.CHAT, ProviderClass.NETWORK, "", "other", "sk-other")
        }
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.NOTES, ProviderClass.LOCAL_SERVER, "http://192.168.1.9/v1", "lan", null)
        }

        assertEquals(ProviderClass.NETWORK, gateway.selected(Role.NOTES).providerClass)
        val profile = gateway.profile(Role.NOTES, ProviderClass.NETWORK)
        assertEquals("https://api.example.test/v1", profile?.endpoint)
        assertEquals("model", profile?.model)
        assertTrue(gateway.hasKey(Role.NOTES))
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `a saved selection and both profiles survive a new gateway instance`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "cloud-model", "sk-cloud")
        gateway.configure(
            Role.NOTES, ProviderClass.LOCAL_SERVER, "http://192.168.1.20:8080/v1", "lan-model", null,
            allowInsecureLocal = true
        )

        val restored = ProviderGateway(config, secrets, clock = { 2_000L }, client = client)

        assertEquals(ProviderClass.LOCAL_SERVER, restored.selected(Role.NOTES).providerClass)
        assertEquals("lan-model", restored.model(Role.NOTES))
        assertTrue(restored.readiness(Role.NOTES) is ProviderReadiness.Ready)
        restored.select(Role.NOTES, ProviderId("openai-compatible"), Consent.NotRequired)
        assertTrue(restored.hasKey(Role.NOTES))
        assertEquals("cloud-model", restored.model(Role.NOTES))
    }

    @Test
    fun `a network selection with no key stays selected and not-ready across reload`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", null)

        val restored = ProviderGateway(config, secrets, clock = { 2_000L }, client = client)

        assertEquals(ProviderClass.NETWORK, restored.selected(Role.NOTES).providerClass)
        val readiness = restored.readiness(Role.NOTES) as ProviderReadiness.NotReady
        assertEquals(ProviderFailureCode.KEY_MISSING, readiness.code)
    }

    @Test
    fun `legacy network key migrates only to its saved endpoint`() {
        config.putLegacy(Role.NOTES, ProviderProfileConfig("https://api.example.test/v1/", "legacy-model"))
        secrets.putLegacy(Role.NOTES, "sk-legacy")

        gateway.migrateLegacy(Role.NOTES, ProviderClass.NETWORK)

        assertEquals(ProviderClass.NETWORK, gateway.selected(Role.NOTES).providerClass)
        assertEquals("https://api.example.test/v1", gateway.endpoint(Role.NOTES))
        assertEquals("legacy-model", gateway.model(Role.NOTES))
        assertTrue(gateway.hasKey(Role.NOTES))
        assertNull(secrets.legacy(Role.NOTES))
        assertNull(config.legacyProfile(Role.NOTES))

        gateway.grant(Role.NOTES, "session-1", 1_000L)
        runBlocking { gateway.chat(Role.NOTES, "session-1", "s", "p") }
        assertEquals("sk-legacy", client.lastApiKey)
    }

    @Test
    fun `legacy local cleartext is retained but defaults to not opted in`() {
        config.putLegacy(Role.NOTES, ProviderProfileConfig("http://192.168.1.30:8080/v1", "legacy-model"))
        secrets.putLegacy(Role.NOTES, "sk-legacy")

        gateway.migrateLegacy(Role.NOTES, ProviderClass.LOCAL_SERVER)

        assertEquals(ProviderClass.LOCAL_SERVER, gateway.selected(Role.NOTES).providerClass)
        assertFalse(gateway.profile(Role.NOTES, ProviderClass.LOCAL_SERVER)?.allowInsecureLocal == true)
        val readiness = gateway.readiness(Role.NOTES) as ProviderReadiness.NotReady
        assertEquals(ProviderFailureCode.CLEARTEXT_NOT_OPTED_IN, readiness.code)
        assertEquals("an unbound legacy key stays encrypted and unused", "sk-legacy", secrets.legacy(Role.NOTES))
        assertFalse(gateway.hasKey(Role.NOTES))
    }

    @Test
    fun `legacy public cleartext is kept as an actionable invalid profile and never enabled`() {
        config.putLegacy(Role.NOTES, ProviderProfileConfig("http://public.example.test/v1", "legacy-model"))
        secrets.putLegacy(Role.NOTES, "sk-legacy")

        gateway.migrateLegacy(Role.NOTES, ProviderClass.NETWORK)

        val readiness = gateway.readiness(Role.NOTES) as ProviderReadiness.NotReady
        assertEquals(ProviderFailureCode.CLEARTEXT_FORBIDDEN, readiness.code)
        assertFalse(gateway.hasKey(Role.NOTES))
        assertEquals("an invalid endpoint cannot acquire or destroy an unbound key", "sk-legacy", secrets.legacy(Role.NOTES))
    }

    @Test
    fun `a profile with an explicit opt-in survives reload and stays usable`() {
        gateway.configure(
            Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER, "http://192.168.1.40:8080/v1", "lan", null,
            allowInsecureLocal = true
        )

        val restored = ProviderGateway(config, secrets, clock = { 2_000L }, client = client)

        assertTrue(restored.profile(Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER)?.allowInsecureLocal == true)
        assertTrue(restored.readiness(Role.SUGGESTIONS) is ProviderReadiness.Ready)
    }

    @Test
    fun `a local name resolving to a public address is blocked at request time`() {
        val guarded = ProviderGateway(
            config, secrets, clock = { 1_000L }, client = client,
            localDestinations = LocalDestinationGuard(
                HostResolver {
                    listOf(
                        java.net.InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 10)),
                        java.net.InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
                    )
                }
            )
        )
        guarded.configure(Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER, "https://192.168.1.10:8443/v1", "m", null)

        val failure = assertThrows(ProviderNotReadyException::class.java) {
            runBlocking { guarded.chat(Role.SUGGESTIONS, "session-1", "s", "p") }
        }
        assertEquals(ProviderFailureCode.LOCAL_DESTINATION_UNSAFE, failure.failureCode)
        assertEquals(0, client.chatCalls)
    }

    @Test
    fun `a local cleartext profile never receives the network key for the same host`(): Unit = runBlocking {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://192.168.1.20:8443/v1", "cloud", "sk-cloud")
        gateway.configure(
            Role.NOTES, ProviderClass.LOCAL_SERVER, "http://192.168.1.20:8443/v1", "lan", null,
            allowInsecureLocal = true
        )

        gateway.chat(Role.NOTES, "session-1", "s", "p")
        assertEquals("", client.lastApiKey)
        assertEquals("lan", client.lastModel)

        gateway.select(Role.NOTES, ProviderId("openai-compatible"), Consent.NotRequired)
        assertTrue(gateway.hasKey(Role.NOTES))
        gateway.grant(Role.NOTES, "session-1", 1_000L)
        gateway.chat(Role.NOTES, "session-1", "s", "p")
        assertEquals("sk-cloud", client.lastApiKey)
    }

    @Test
    fun `configuration and reload never call an endpoint`() {
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://api.example.test/v1", "model", "sk-test")
        val restored = ProviderGateway(config, secrets, clock = { 2_000L }, client = client)

        restored.configuration(Role.NOTES)
        restored.readiness(Role.NOTES)
        restored.profile(Role.NOTES, ProviderClass.NETWORK)

        assertEquals(0, client.modelCalls)
        assertEquals(0, client.chatCalls)
        assertEquals(0, client.transcribeCalls)
    }

    @Test
    fun `key removal is validated with the candidate before it mutates the working profile`() {
        val endpoint = "https://api.example.test/v1"
        val key = ProviderProfileKey(Role.NOTES, ProviderClass.NETWORK, endpoint)
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, endpoint, "model", "sk-fixture")
        assertThrows(EgressNotPermittedException::class.java) {
            gateway.configure(Role.NOTES, ProviderClass.NETWORK, "https://user:pass@bad.test", "model", "")
        }
        assertEquals("sk-fixture", secrets.get(key))
        gateway.configure(Role.NOTES, ProviderClass.NETWORK, endpoint, "model", "")
        assertNull(secrets.get(key))
        assertEquals(ProviderClass.NETWORK, gateway.selected(Role.NOTES).providerClass)
        assertEquals(ProviderFailureCode.KEY_MISSING, (gateway.readiness(Role.NOTES) as ProviderReadiness.NotReady).code)
    }

    @Test
    fun `configuration exposes every supported class and saved profile`() {
        gateway.configure(Role.CHAT, ProviderClass.NETWORK, "https://api.example.test/v1", "cloud", "sk")
        val configuration = gateway.configuration(Role.CHAT)

        assertEquals(ProviderClass.NETWORK, configuration.providerClass)
        assertEquals(ProviderClassPolicy.supportedClasses(Role.CHAT), configuration.supportedClasses)
        assertNotNull(configuration.savedProfiles[ProviderClass.NETWORK])
        assertEquals(ProviderReadiness.Ready, configuration.readiness)
    }
}
