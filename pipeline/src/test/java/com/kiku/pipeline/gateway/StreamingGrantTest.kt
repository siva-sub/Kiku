package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingGrantTest {
    @Test
    fun `only accepted payloads count and revocation precedes the next enqueue`() {
        val credential = EgressCredential(ProviderClass.DEEPGRAM, "https://example.test", "nova-3", "synthetic")
        var valid = true
        val records = mutableListOf<Pair<Long, Long>>()
        val grant = StreamingGrant(credential, { valid }, { start, bytes -> records += start to bytes }, { 42 })
        assertTrue(grant.send(32) { true })
        assertFalse(grant.send(16) { false })
        assertTrue(grant.send(8) { true })
        valid = false
        assertThrows(EgressNotPermittedException::class.java) { grant.send(4) { error("sent without consent") } }
        grant.close()
        grant.close()
        valid = true
        assertThrows(EgressNotPermittedException::class.java) { grant.send(1) { true } }
        assertEquals(listOf(42L to 40L), records)
    }
}
