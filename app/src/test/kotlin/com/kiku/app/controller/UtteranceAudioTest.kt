package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.FloatArrayAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UtteranceAudioTest {

    private fun line(startMs: Long, endMs: Long) = Utterance(
        id = "u1",
        sessionId = "s1",
        stream = Stream.THEM,
        speaker = SpeakerLabel.Remote(2),
        text = "hello",
        startMs = startMs,
        endMs = endMs
    )

    private fun source(ms: Long) = FloatArrayAudioSource(FloatArray((ms * 16).toInt()) { 0.5f })

    @Test
    fun `reads exactly the utterance window`() {
        val samples = UtteranceAudio.samples(line(1_000, 1_500), source(3_000))
        assertNotNull(samples)
        assertEquals(8_000, samples!!.size)
    }

    @Test
    fun `a window past the end of the tape is clamped, not padded`() {
        val samples = UtteranceAudio.samples(line(2_500, 5_000), source(3_000))
        assertEquals(8_000, samples!!.size)
    }

    @Test
    fun `an empty or inverted window is no audio`() {
        assertNull(UtteranceAudio.samples(line(2_000, 2_000), source(3_000)))
        assertNull(UtteranceAudio.samples(line(2_500, 2_000), source(3_000)))
        assertNull(UtteranceAudio.samples(line(9_000, 10_000), source(3_000)))
    }
}
