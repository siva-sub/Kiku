package com.kiku.pipeline.gateway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepgramProtocolTest {

    @Test
    fun `mixed incomplete and invalid words never inherit the first speaker`() {
        for (second in listOf("1", "null", "-1", "1.5", "\"0\"")) {
            val result = DeepgramProtocol.event(
                """{"type":"Results","channel":{"alternatives":[{"transcript":"a b",
                "words":[{"word":"a","speaker":0},{"word":"b","speaker":$second}]}]}}"""
            ) as DeepgramEvent.Results
            assertEquals("a b", result.transcript)
            assertEquals(null, result.speaker)
        }
    }

    @Test
    fun `pre-recorded response exposes the transcript`() {
        val body = """{"metadata":{"request_id":"x"},"results":{"channels":[{"alternatives":[
            {"transcript":"ship it Friday","confidence":0.98,"words":[]}]}]}}"""
        assertEquals("ship it Friday", DeepgramProtocol.restTranscript(body))
        assertEquals(null, DeepgramProtocol.restTranscript("not json"))
    }

    @Test
    fun `live results carry finality, timings and the diarized speaker`() {
        val body = """{"type":"Results","is_final":true,"speech_final":false,"start":1.5,"duration":2.25,
            "channel":{"alternatives":[{"transcript":"hello there","words":[{"word":"hello","speaker":1}]}]}}"""
        val event = DeepgramProtocol.event(body) as DeepgramEvent.Results
        assertEquals("hello there", event.transcript)
        assertTrue(event.isFinal)
        assertEquals(1.5, event.startSeconds, 0.0)
        assertEquals(2.25, event.durationSeconds, 0.0)
        assertEquals(1, event.speaker)
    }

    @Test
    fun `stream URL is derived from the endpoint and toggles diarization`() {
        val base = DeepgramProtocol.streamUrl("https://api.deepgram.com", "nova-3", diarize = false)
        assertTrue(base.startsWith("wss://api.deepgram.com/v1/listen?"))
        assertTrue(base.contains("encoding=linear16"))
        assertTrue(base.contains("sample_rate=16000"))
        assertTrue(base.contains("interim_results=true"))
        assertTrue(!base.contains("diarize_model"))

        val diarized = DeepgramProtocol.streamUrl("https://api.deepgram.com/v1/listen", "nova-3", diarize = true)
        assertTrue(diarized.startsWith("wss://api.deepgram.com/v1/listen?"))
        assertTrue(diarized.contains("diarize_model=latest"))
        assertEquals(1, Regex("/v1/listen").findAll(diarized).count())
    }

    @Test
    fun `speech events and errors are decoded without text`() {
        assertEquals(DeepgramEvent.SpeechStarted(1.0), DeepgramProtocol.event("""{"type":"SpeechStarted","timestamp":1.0}"""))
        assertEquals(DeepgramEvent.UtteranceEnd(2.5), DeepgramProtocol.event("""{"type":"UtteranceEnd","last_word_end":2.5}"""))
        val failure = DeepgramProtocol.event("""{"type":"Error","description":"bad config"}""") as DeepgramEvent.Failure
        assertEquals("bad config", failure.description)
        assertEquals(DeepgramEvent.Ignored, DeepgramProtocol.event("""{"type":"Metadata"}"""))
    }
}
