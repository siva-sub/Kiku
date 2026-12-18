package com.kiku.pipeline.asr

import com.kiku.core.SpeechCue
import com.kiku.core.Stream
import com.kiku.pipeline.gateway.AsrTurn
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveCommitTest {
    private val span = SpeechSpan("s", Stream.THEM, 80_000, 96_000, 16_000)
    private val turns = listOf(
        AsrTurn(2100, 2400, "Hi!", 0, listOf(
            SpeechCue("coughing", 1000, 2000, "ElevenLabs"),
            SpeechCue("whispering", 1900, 2150, "ElevenLabs"),
        )),
        AsrTurn(2500, 2800, "Yes.", 1, listOf(
            SpeechCue("laughter", 2900, 3100, "ElevenLabs"),
            SpeechCue("music", 3000, 3400, "ElevenLabs"),
        )),
    )
    private val whispering = SpeechCue("whispering", 5000, 5150, "ElevenLabs")
    private val laughter = SpeechCue("laughter", 5900, 6000, "ElevenLabs")

    @Test fun socketCuesFollowTheirOwnTurnAndClipToTheTransmittedWindow() {
        val lines = LiveCommit("Hi! Yes.", 32_000, turns, mapOf(1 to 2)).segments(span)
        assertEquals(listOf("Hi!", "Yes."), lines.map { it.text })
        assertEquals(listOf(0, 2), lines.map { it.providerSpeaker })
        assertEquals(listOf(5100L, 5500L), lines.map { it.span.startMs })
        assertEquals(listOf(5400L, 5800L), lines.map { it.span.endMs })
        assertEquals(listOf(listOf(whispering), listOf(laughter)), lines.map { it.speechCues })
    }

    @Test fun withoutDiarizationTheSingleOriginalLineStillCarriesTheObservedCues() {
        val plain = turns.map { it.copy(speaker = null) }
        val line = LiveCommit("Hi! Yes.", 32_000, plain, emptyMap()).segments(span).single()
        assertEquals("Hi! Yes.", line.text)
        assertEquals(null, line.providerSpeaker)
        assertEquals(span, line.span)
        assertEquals(listOf(whispering, laughter), line.speechCues)
    }
}
