package com.kiku.app.controller

import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptAlignmentTest {
    private val ana = SpeakerLabel.Named(SpeakerId("a"), "Ana")
    private val ben = SpeakerLabel.Named(SpeakerId("b"), "Ben")
    private val track = SpeakerLabel.Remote(1)
    private fun row(id: String, label: SpeakerLabel, start: Long, end: Long) =
        Utterance(id, "m", Stream.THEM, label, "test", startMs = start, endMs = end)
    private val prior = listOf(row("a", ana, 0, 4000), row("b", ben, 4200, 8000), row("c", ana, 8300, 11600))

    @Test fun twoCleanVotesFollowTimeNotProviderNumbers() {
        val next = listOf(row("p", track, 120, 3800), row("q", SpeakerLabel.Remote(4), 4200, 7800),
            row("r", track, 8600, 11500))
        assertEquals(listOf(ana, SpeakerLabel.Remote(4), ana), alignSpeakers(prior, next).map { it.speaker })
    }

    @Test fun mixedOrStaleVotesNeverTransferANameOrAuthenticateTheOwner() {
        val next = listOf(row("p", track, 0, 3900), row("q", track, 4400, 8000))
        assertEquals(next, alignSpeakers(prior, next))
        val original = listOf(row("a", ana, 0, 3900), row("b", ana, 4200, 8100))
        assertEquals(next, alignSpeakers(original + row("c", ben, 1000, 3000), next))
        assertEquals(next, alignSpeakers(original.map { it.copy(speaker = SpeakerLabel.You) }, next))
        assertEquals(next, alignSpeakers(original.map { it.copy(hiddenByUser = true) }, next))
        assertEquals(next, alignSpeakers(original.map { it.copy(sessionId = "other") }, next))
        assertEquals(next, alignSpeakers(listOf(row("a", ana, 0, 8000)), next))
    }
}
