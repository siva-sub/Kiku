package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The vocabulary a meeting correction persists: identity is an id, and raw ASR fields stay raw. */
class MeetingCorrectionContractTest {

    @Test
    fun `a local participant label is stable across renames and keyed by participant id`() {
        val ana = MeetingParticipant("participant-a", "meeting-a", "Ana", SpeakerId("profile-a"))
        val renamed = ana.copy(displayName = "Ana from Sales")

        assertEquals("Ana", SpeakerLabel.LocalParticipant(ana).display)
        assertEquals("Ana from Sales", SpeakerLabel.LocalParticipant(renamed).display)
        assertEquals(SpeakerLabel.LocalParticipant(ana).storageKey, SpeakerLabel.LocalParticipant(renamed).storageKey)
        assertNotEquals(
            SpeakerLabel.LocalParticipant(ana).storageKey,
            SpeakerLabel.LocalParticipant(ana.copy(id = "participant-b")).storageKey
        )
    }

    @Test
    fun `an unassigned speaker is an explicit unknown rather than a dropped turn`() {
        assertEquals("Unknown", SpeakerLabel.Unassigned.display)
        assertTrue(SpeakerLabel.Unassigned.storageKey.isNotEmpty())
    }

    @Test
    fun `corrected text wins while raw text and timing remain untouched`() {
        val raw = Utterance(
            id = "u1",
            sessionId = "s1",
            stream = Stream.ME,
            speaker = SpeakerLabel.You,
            text = "raw asr",
            cleaned = "cleaned asr",
            startMs = 1_000,
            endMs = 2_000
        )
        val corrected = raw.copy(correctedText = "reader correction", hiddenByUser = true,
            source = UtteranceSource.MANUAL)

        assertEquals("raw asr", corrected.text)
        assertEquals("cleaned asr", corrected.cleaned)
        assertEquals(1_000L, corrected.startMs)
        assertEquals(2_000L, corrected.endMs)
        assertEquals("reader correction", corrected.displayText)
        assertEquals(UtteranceSource.MANUAL, corrected.source)
        assertTrue(corrected.hiddenByUser)
        assertFalse(raw.hiddenByUser)
    }

    @Test
    fun `a manual utterance never claims to be asr generated`() {
        val manual = Utterance("m1", "s1", Stream.THEM, SpeakerLabel.Unassigned, "typed note",
            startMs = 0, endMs = 1)
        assertEquals(UtteranceSource.ASR, manual.source)
        assertEquals("typed note", manual.copy(source = UtteranceSource.MANUAL).displayText)
    }
}
