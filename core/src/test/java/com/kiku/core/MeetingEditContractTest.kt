package com.kiku.core

import org.junit.Assert.*
import org.junit.Test

class MeetingEditContractTest {
    @Test fun `a local rename preserves participant identity and the optional global profile link`() {
        val original = MeetingParticipant("local-a", "meeting-a", "Ana", SpeakerId("profile-a"))
        val renamed = original.copy(displayName = "Ana from Sales")
        assertEquals(original.id, renamed.id)
        assertEquals(original.profileId, renamed.profileId)
        assertEquals("Ana", original.displayName)
        assertEquals("meeting-a", renamed.sessionId)
    }

    @Test fun `turn selection requires actual stable utterance ids`() {
        assertThrows(IllegalArgumentException::class.java) { SpeakerCorrectionScope.Utterances(emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { SpeakerCorrectionScope.Utterances(setOf("")) }
        assertEquals(setOf("u1", "u2"), SpeakerCorrectionScope.Utterances(setOf("u1", "u2")).utteranceIds)
    }

    @Test fun `a participant name cannot violate the meeting format`() {
        assertThrows(IllegalArgumentException::class.java) { MeetingParticipant("a", "m", "") }
        assertThrows(IllegalArgumentException::class.java) { MeetingParticipant("a", "m", "Ana: CEO") }
    }
}
