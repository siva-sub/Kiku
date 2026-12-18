package com.kiku.pipeline.session

import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerLabelUnknownTest {

    private fun utterance(speaker: SpeakerLabel) = Utterance(
        id = "u1",
        sessionId = "s1",
        stream = Stream.THEM,
        speaker = speaker,
        text = "hello",
        startMs = 0,
        endMs = 1_000
    )

    @Test
    fun `an unknown remote speaker is persisted as unknown, not as Them`() {
        val fields = SessionEvent.Heard(utterance(SpeakerLabel.Unknown)).fields()
        assertEquals("unknown_speaker", fields["speaker"])
        assertEquals("Speaker unknown", fields["speaker_display"])
    }

    @Test
    fun `overlap and local labels roundtrip as structural labels with raw word times intact`() {
        listOf(SpeakerLabel.Overlap, SpeakerLabel.Local(2), SpeakerLabel.Unknown).forEach { speaker ->
            val line = utterance(speaker).copy(text = "\"கி\" and Han", cleaned = "Edited", rawWordTimings = listOf(
                RawWordTiming("\"கி\"", 161, 1921), RawWordTiming("and", 1923, 2881), RawWordTiming("Han", 2913, 6001)
            ))
            val fields = SessionEvent.Heard(line).withKind()
            assertEquals(line, (SessionEvent.from(Json.encodeFlat(fields)) as SessionEvent.Heard).utterance)
            val damaged = fields + ("raw_word_times_16khz_v1" to "malformed")
            val restored = (SessionEvent.from(Json.encodeFlat(damaged)) as SessionEvent.Heard).utterance
            assertEquals(line.copy(rawWordTimings = emptyList()), restored)
        }
    }

    @Test
    fun `unknown is distinct from Them in storage`() {
        val unknown = SessionEvent.Heard(utterance(SpeakerLabel.Unknown)).fields()["speaker"]
        val them = SessionEvent.Heard(utterance(SpeakerLabel.Them)).fields()["speaker"]
        assertEquals("unknown_speaker", unknown)
        assertEquals("them", them)
    }
}
