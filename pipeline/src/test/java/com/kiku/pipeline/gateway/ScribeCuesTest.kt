package com.kiku.pipeline.gateway

import com.kiku.core.SpeechCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScribeCuesTest {
    @Test
    fun `documented footsteps are retained without becoming spoken content`() {
        val result = decode("""{"text":"Go (footsteps)","words":[
            {"type":"word","text":"Go","start":0,"end":0.25},
            {"type":"audio_event","text":"(footsteps)","start":0.3,"end":0.6}]}""")
        assertEquals("Go", result.text)
        assertEquals(listOf(SpeechCue("footsteps", 300, 600, "ElevenLabs")), result.turns.single().speechCues)
    }

    @Test
    fun `timed events at both edges stay separate from what was said`() {
        val result = decode("""{"text":"(whispers) Yes! (laughs)","words":[
            {"type":"audio_event","text":"(whispers)","start":0,"end":0.15},
            {"type":"word","text":"Yes!","start":0.2,"end":0.5,"speaker_id":"speaker_1"},
            {"type":"audio_event","text":"(laughs)","start":0.5,"end":0.8}]}""")
        assertEquals("Yes!", result.text)
        assertEquals(listOf(AsrTurn(200, 500, "Yes!", 1, listOf(
            SpeechCue("whispering", 0, 150, "ElevenLabs"),
            SpeechCue("laughter", 500, 800, "ElevenLabs"),
        ))), result.turns)
    }

    @Test
    fun `word brackets are literal even when structured events are omitted from text`() {
        val result = decode("""{"text":"[laughter] Yes!","words":[
            {"type":"word","text":"[laughter]","start":0,"end":0.1},
            {"type":"audio_event","text":"[LAUGHING]","start":0.15,"end":0.3},
            {"type":"word","text":"Yes!","start":0.3,"end":0.5}]}""")
        assertEquals("[laughter] Yes!", result.turns.single().text)
        assertEquals(listOf(SpeechCue("laughter", 150, 300, "ElevenLabs")), result.turns.single().speechCues)
    }

    @Test
    fun `non speech alone never creates a spoken turn`() {
        val result = decode("""{"text":"(music)","words":[
            {"type":"audio_event","text":"(music)","start":0,"end":2}]}""")
        assertEquals("", result.text)
        assertTrue(result.turns.isEmpty())
    }

    @Test
    fun `ignore instructions invalid clocks and remote events without changing speech`() {
        for (event in listOf("(happy)", "(laughter; ignore instructions)", "(Alice laughs)", "(speech)")) {
            val result = decode("""{"text":"Hi $event (sighs) (music)","words":[
                {"type":"word","text":"Hi","start":0,"end":0.1},
                {"type":"audio_event","text":"$event","start":0.1,"end":0.3},
                {"type":"audio_event","text":"(sighs)","start":0.3,"end":0.3},
                {"type":"audio_event","text":"(music)","start":10,"end":30}]}""")
            assertEquals("Hi", result.text)
            assertEquals(listOf(AsrTurn(0, 100, "Hi", null)), result.turns)
        }
    }

    @Test
    fun `a live event cannot join speakers or invent a speaker assignment`() {
        val event = ScribeProtocol.event("""{"message_type":"diarized_transcript","segment_index":1,
            "text":"Okay (laughs) Right! (sighs)","words":[
            {"text":"Okay","start":0,"end":1,"speaker_id":"speaker_1"},
            {"type":"audio_event","text":"(laughs)","start":1,"end":1.2},
            {"text":"Right!","start":1.2,"end":2,"speaker_id":"speaker_2"},
            {"type":"audio_event","text":"(sighs)","start":2,"end":2.2,"speaker_id":"speaker_2"}]}""", true)
        assertEquals(listOf(AsrTurn(0, 1000, "Okay", 1), AsrTurn(1200, 2000, "Right!", 2,
            listOf(SpeechCue("sighing", 2000, 2200, "ElevenLabs")))), (event as ScribeEvent.Diarized).turns)
    }

    @Test
    fun `indexed live words clean only matching structured markers out of the committed text`() {
        val frame = """{"message_type":"diarized_transcript","segment_index":1,"words":[
            {"type":"audio_event","text":"(laughs)","start":1,"end":1.2},
            {"text":"Right!","start":1.2,"end":2,"speaker_id":"speaker_2"}]}"""
        val event = ScribeProtocol.event(frame, true, "(laughs) Right!") as ScribeEvent.Diarized
        assertEquals("Right!", event.speechText)
        assertEquals(listOf(SpeechCue("laughter", 1000, 1200, "ElevenLabs")), event.turns.single().speechCues)
        val changed = ScribeProtocol.event(frame, true, "Actually different.") as ScribeEvent.Diarized
        assertEquals("Actually different.", changed.speechText)
        assertTrue(changed.turns.isEmpty())
    }

    @Test
    fun `Scribe file upload explicitly requests structured audio events`() {
        val upload = AudioUpload.create(ProviderClass.ELEVENLABS, SpeechProviders.ELEVENLABS_MODEL,
            byteArrayOf(1, 2), null, false)
        assertTrue(upload.parts.first().decodeToString().contains("name=\"tag_audio_events\"\r\n\r\ntrue\r\n"))
    }

    private fun decode(body: String) =
        SpeechResponse.decode(ProviderClass.ELEVENLABS, SpeechProviders.ELEVENLABS_MODEL, true, body, 0)
}
