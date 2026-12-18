package com.kiku.pipeline.gateway

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SystemRecognizerAuditTest {
    @Test fun `a selected system recognizer is audited without guessing its network route`() = runBlocking {
        val gateway = ProviderGateway(InMemoryProviderConfigStore(), InMemoryProviderSecretStore())
        val system = gateway.providers(Role.ASR).single { it.providerClass == ProviderClass.SYSTEM_RECOGNIZER }
        gateway.select(Role.ASR, system.id, Consent.NotRequired)
        val answer = gateway.authorise(Role.ASR, "meeting-a", 32000L) { "recognizer result" }
        assertEquals("recognizer result", answer)
        val audit = gateway.auditRecordsFor("meeting-a").single()
        assertEquals(system.id, audit.providerId)
        assertEquals(32000L, audit.bytesOut)
        assertFalse(audit.consentedThisSession)
    }
}
