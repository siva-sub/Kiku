package com.kiku.core

import org.junit.Assert.*
import org.junit.Test

class OwnerProfileTest {
    @Test fun `owner status belongs to an explicit profile not the mic stream`() {
        val profile = SpeakerProfile(SpeakerId("owner"), "Reader", NameSource.TYPED,
            createdAtMs = 1, isOwner = true)
        assertTrue(profile.isOwner)
        assertFalse(profile.copy(isOwner = false).isOwner)
    }
}
