package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Stream
import com.kiku.pipeline.gateway.AsrResult
import com.kiku.pipeline.gateway.AsrTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderTurnsTest {
    @Test fun fileCuesUseTheChunkClockWithoutChangingWordsOrSpeakerBounds() {
        val cues = listOf(
            SpeechCue("whispering", 30, 150, "ElevenLabs"),
            SpeechCue("laughter", 900, 1200, "ElevenLabs"),
            SpeechCue("coughing", 1000, 1300, "ElevenLabs"),
        )
        val result = AsrResult("Not now.", "scribe_v2", listOf(AsrTurn(100, 800, "Not now.", 3, cues)))
        val line = ProviderTurns().file("s", 600_000, 601_000, result).single()
        assertEquals("Not now.", line.text)
        assertEquals(SpeakerLabel.Remote(1), line.speaker)
        assertEquals(600_100L, line.startMs)
        assertEquals(600_800L, line.endMs)
        assertEquals(listOf(
            SpeechCue("whispering", 600_030, 600_150, "ElevenLabs"),
            SpeechCue("laughter", 600_900, 601_000, "ElevenLabs"),
        ), line.speechCues)
    }

    @Test fun timedFileTurnsClampToTheirRequestAndNeverLinkAnonymousSpeakersAcrossChunks() {
        val turns = ProviderTurns()
        val cloud = AsrResult("Hello again", "nova-3", listOf(
            AsrTurn(0, 2700, "Hello", 0), AsrTurn(2700, 5300, "again", 1)))
        val first = turns.file("s", 0, 5000, cloud)
        val next = turns.file("s", 5000, 10000, cloud)
        assertEquals(listOf(0L, 2700L, 5000L, 7700L), (first + next).map { it.startMs })
        assertEquals(10000L, next.last().endMs)
        assertEquals((1..4).map { SpeakerLabel.Remote(it) }, (first + next).map { it.speaker })
        assertEquals(4, (first + next).map { it.id }.toSet().size)
        val plain = turns.file("s", 10_000, 20_000, AsrResult("Still here", "scribe_v2"))
        assertEquals(SpeakerLabel.Unknown, plain.single().speaker)
        assertTrue(turns.file("s", 20_000, 22_000, AsrResult("", "model")).isEmpty())
    }

    @Test fun sameLiveIndexIsIndependentPerStreamAndNeverAuthenticatesAnOwner() {
        val turns = ProviderTurns()
        assertEquals(SpeakerLabel.Remote(1), turns.live(Stream.THEM, 7))
        assertEquals(SpeakerLabel.Local(1), turns.live(Stream.ME, 7))
        assertEquals(SpeakerLabel.Local(2), turns.live(Stream.ME, 2))
        assertEquals(SpeakerLabel.Local(1), turns.live(Stream.ME, 7))
        assertEquals(SpeakerLabel.Unknown, turns.live(Stream.ME, null))
        val changes = turns.merge(Stream.ME, linkedMapOf(7 to 2, 2 to 8))
        assertEquals(SpeakerLabel.Local(3), changes[SpeakerLabel.Local(1)])
        assertEquals(SpeakerLabel.Local(3), turns.live(Stream.ME, 7))
        assertEquals(SpeakerLabel.Remote(1), turns.live(Stream.THEM, 7))
    }
}
