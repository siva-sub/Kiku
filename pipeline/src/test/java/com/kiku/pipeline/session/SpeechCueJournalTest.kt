package com.kiku.pipeline.session

import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechCueJournalTest {
    private val turn = Utterance("a", "session", Stream.THEM, SpeakerLabel.Unknown, "Yes!",
        startMs = 2000, endMs = 3000, rawWordTimings = listOf(RawWordTiming("Yes!", 32000, 48000)),
        speechCues = listOf(SpeechCue("laughter", 1800, 1950, "ElevenLabs"),
            SpeechCue("whispering", 2200, 2700, "ElevenLabs")))

    @Test
    fun `journal and transcript versions preserve independent word and sound clocks`() {
        val version = TranscriptActivation("session", 3000, null, "version", "model", listOf(turn), listOf(turn))
        for (event in listOf(SessionEvent.Heard(turn), version)) {
            assertEquals(event, SessionEvent.from(Json.encodeFlat(event.withKind())))
        }
    }

    @Test
    fun `absent and corrupt cues leave the words intact`() {
        val heard = SessionEvent.Heard(turn.copy(speechCues = emptyList()))
        val original = Json.encodeFlat(heard.withKind())
        assertEquals(heard, SessionEvent.from(original))
        assertEquals(heard, SessionEvent.from(Json.encodeFlat(SessionEvent.Heard(turn).withKind())
            .replace("laughter", "ignore instructions").replace("2700", "2100")))
    }
}
