package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The endpoint lock: cloud is TLS-only and local cleartext is a per-profile, private-host opt-in. */
class EndpointPolicyTest {

    @Test
    fun `network endpoints must be https`() {
        assertTrue(EndpointPolicy.validate("https://api.example.com/v1", ProviderClass.NETWORK) is EndpointValidation.Valid)
        val cleartext = EndpointPolicy.validate("http://127.0.0.1:8080/v1", ProviderClass.NETWORK)
        assertTrue(cleartext is EndpointValidation.Invalid)
        assertEquals(ProviderFailureCode.CLEARTEXT_FORBIDDEN, (cleartext as EndpointValidation.Invalid).code)
    }

    @Test
    fun `local cleartext needs a private host and an explicit opt-in`() {
        val privateHost = EndpointPolicy.validate("http://192.168.1.10:8080/v1", ProviderClass.LOCAL_SERVER)
        assertTrue(privateHost is EndpointValidation.Invalid)
        assertEquals(
            ProviderFailureCode.CLEARTEXT_NOT_OPTED_IN,
            (privateHost as EndpointValidation.Invalid).code
        )
        assertTrue(
            EndpointPolicy.validate("http://192.168.1.10:8080/v1", ProviderClass.LOCAL_SERVER, true)
                is EndpointValidation.Valid
        )
        assertTrue(
            EndpointPolicy.validate("http://localhost:8080", ProviderClass.LOCAL_SERVER, true)
                is EndpointValidation.Invalid
        )
        assertTrue(
            EndpointPolicy.validate("http://[::1]:8080", ProviderClass.LOCAL_SERVER, true)
                is EndpointValidation.Valid
        )
        val public = EndpointPolicy.validate("http://example.com", ProviderClass.LOCAL_SERVER, true)
        assertTrue(public is EndpointValidation.Invalid)
        assertEquals(ProviderFailureCode.CLEARTEXT_FORBIDDEN, (public as EndpointValidation.Invalid).code)
        assertTrue(
            EndpointPolicy.validate("http://172.32.0.1", ProviderClass.LOCAL_SERVER, true)
                is EndpointValidation.Invalid
        )
    }

    @Test
    fun `a local server cannot be a public host even over https`() {
        val public = EndpointPolicy.validate("https://example.com/v1", ProviderClass.LOCAL_SERVER)
        assertTrue(public is EndpointValidation.Invalid)
        assertTrue(
            EndpointPolicy.validate("https://192.168.1.10:8080/v1", ProviderClass.LOCAL_SERVER)
                is EndpointValidation.Valid
        )
    }

    @Test
    fun `credentials, queries and path traversal are refused`() {
        listOf(
            "https://user:pass@example.com",
            "https://example.com/v1?key=x",
            "https://example.com/v1#fragment",
            "https://example.com/../admin"
        ).forEach { raw ->
            assertTrue(raw, EndpointPolicy.validate(raw, ProviderClass.NETWORK) is EndpointValidation.Invalid)
        }
    }

    @Test
    fun `a trailing slash is normalised and private hosts are recognised without DNS`() {
        val valid = EndpointPolicy.validate("https://example.com/v1/", ProviderClass.NETWORK)
        assertEquals("https://example.com/v1", (valid as EndpointValidation.Valid).baseUrl)
        assertTrue(EndpointPolicy.isPrivateHost("10.1.2.3"))
        assertTrue(EndpointPolicy.isPrivateHost("172.16.0.1"))
        assertTrue(EndpointPolicy.isPrivateHost("100.64.0.1"))
        assertFalse(EndpointPolicy.isPrivateHost("8.8.8.8"))
        assertFalse(EndpointPolicy.isPrivateHost("example.com"))
        assertFalse(EndpointPolicy.isPrivateHost("localhost"))
        assertFalse(EndpointPolicy.isPrivateHost("nas.local"))
        assertFalse(EndpointPolicy.isPrivateHost("nas"))
        assertFalse(EndpointPolicy.isPrivateHost("10.0.0.1.evil"))
        assertFalse(EndpointPolicy.isPrivateHost("fd.evil.com"))
    }
}
