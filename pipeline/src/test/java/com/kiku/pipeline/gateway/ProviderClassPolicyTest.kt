package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The role/class matrix is the single source the UI and gateway both read. */
class ProviderClassPolicyTest {

    @Test
    fun `text generation may use network but embeddings remain private`() {
        assertTrue(ProviderClassPolicy.supports(Role.CHAT, ProviderClass.NETWORK))
        assertTrue(ProviderClassPolicy.supports(Role.SUGGESTIONS, ProviderClass.NETWORK))
        assertFalse(ProviderClassPolicy.supports(Role.SUGGESTIONS, ProviderClass.DEEPGRAM))
        assertFalse(ProviderClassPolicy.supports(Role.EMBEDDINGS, ProviderClass.NETWORK))
        assertTrue(ProviderClassPolicy.supports(Role.SUGGESTIONS, ProviderClass.LOCAL_SERVER))
        assertTrue(ProviderClassPolicy.supports(Role.EMBEDDINGS, ProviderClass.LOCAL_SERVER))
    }

    @Test
    fun `the system recognizer is an ASR implementation only`() {
        assertTrue(ProviderClassPolicy.supports(Role.ASR, ProviderClass.SYSTEM_RECOGNIZER))
        listOf(Role.NOTES, Role.SUGGESTIONS, Role.EMBEDDINGS, Role.CHAT).forEach { role ->
            assertFalse(role.name, ProviderClassPolicy.supports(role, ProviderClass.SYSTEM_RECOGNIZER))
        }
    }

    @Test
    fun `every role keeps on-device first and local server available`() {
        Role.entries.forEach { role ->
            assertEquals(ProviderClass.ON_DEVICE, ProviderClassPolicy.supportedClasses(role).first())
            assertTrue(role.name, ProviderClassPolicy.supports(role, ProviderClass.LOCAL_SERVER))
        }
    }

    @Test
    fun `requiring an unsupported class names the cause`() {
        val failure = assertThrows(EgressNotPermittedException::class.java) {
            ProviderClassPolicy.requireSupported(Role.EMBEDDINGS, ProviderClass.NETWORK)
        }
        assertEquals(ProviderFailureCode.ROLE_NOT_SUPPORTED, failure.failureCode)
    }
}
