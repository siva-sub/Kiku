package com.kiku.pipeline.gateway

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AsrTurnsTest {
    @Test
    fun `Scribe simultaneous words attach to their own speaker without made up time`() {
        val words = json("""[
            {"text":"Go","start":1,"end":1.1,"speaker_id":"speaker_0"},
            {"text":"now","start":1.1,"end":1.1,"speaker_id":"speaker_0"},
            {"text":"I","start":1.1,"end":1.1,"speaker_id":"speaker_1"},
            {"text":"am","start":1.1,"end":1.1,"speaker_id":"speaker_1"},
            {"text":"here","start":1.1,"end":1.35,"speaker_id":"speaker_1"},
            {"text":"啊","start":1.35,"end":1.35,"speaker_id":"speaker_1"}]""")
        val lines = listOf(AsrTurn(1000, 1100, "Go now", 0), AsrTurn(1100, 1350, "I am here啊", 1))
        assertEquals(lines, AsrTurns.elevenLabs(words, true, "Go now I am here啊"))
        assertTrue(AsrTurns.elevenLabs(words, true, "Go now I am here啊 omitted").isEmpty())
        assertTrue(AsrTurns.elevenLabs(json("""[{"text":"I","start":1,"end":1}]"""), true).isEmpty())
    }

    @Test
    fun `speaker changes, spaces and punctuation retain all multilingual text`() {
        val words = json("""[
            {"text":"Bonjour","start":0.1,"end":0.4,"speaker_id":"speaker_0"},
            {"text":" ","type":"spacing"},
            {"text":"Léa!","start":0.4,"end":0.7,"speaker_id":"speaker_0"},
            {"text":"你","start":0.7,"end":1,"speaker_id":"speaker_1"},
            {"text":"好。","start":1,"end":1.2,"speaker_id":"speaker_1"},
            {"text":"Oui.","start":1.3,"end":1.5,"speaker_id":"speaker_0"}]""")
        val text = "Bonjour Léa! 你好。 Oui."
        assertEquals(listOf(
            AsrTurn(100, 700, "Bonjour Léa!", 0), AsrTurn(700, 1200, "你好。", 1), AsrTurn(1300, 1500, "Oui.", 0)
        ), AsrTurns.elevenLabs(words, true, text))
        assertEquals(listOf(AsrTurn(100, 1500, text, null)), AsrTurns.elevenLabs(words, false, text))
    }

    @Test
    fun `Deepgram word timing survives opt-out but speaker assignments do not`() {
        val words = json("""[
            {"word":"ok","punctuated_word":"OK.","start":0.04,"end":0.65,"speaker":0},
            {"word":"next","punctuated_word":"Next?","start":2,"end":3,"speaker":1}]""")
        assertEquals(listOf(AsrTurn(40, 650, "OK.", null), AsrTurn(2000, 3000, "Next?", null)),
            AsrTurns.deepgram(words, false, "OK. Next?"))
        assertEquals(listOf(0, 1), AsrTurns.deepgram(words, true).map { it.speaker })
    }

    @Test
    fun `quotes and untimed punctuation belong to the right speakers`() {
        val words = json("""[
            {"text":"Hi","start":0.1,"end":0.3,"speaker_id":"speaker_0"},
            {"text":"!","start":0.3,"end":0.3,"speaker_id":"speaker_0"},
            {"text":"Next","start":0.5,"end":0.9,"speaker_id":"speaker_1"}]""")
        assertEquals(listOf(AsrTurn(100, 300, "Hi!", 0), AsrTurn(500, 900, "“Next?”", 1)),
            AsrTurns.elevenLabs(words, true, "Hi! “Next?”"))
    }

    @Test
    fun `incomplete or invalid timings never yield a partial transcript`() {
        val first = """{"word":"ok","start":0.1,"end":0.4,"speaker":0}"""
        val rest = """{"word":"yes","start":1,"end":1.3,"speaker":1}"""
        val text = "OK. Yes!"
        assertTrue(AsrTurns.deepgram(json("[$first]"), true, text).isEmpty())
        listOf("false", "{}", "null", rest.replace("1.3", "1e100"), rest.replace("1.3", "0.9"),
            rest.replace("1.3", "-1"), rest.replace("1.3", "false")).forEach { bad ->
            assertTrue(AsrTurns.deepgram(json("[$first,$bad]"), true, text).isEmpty())
        }
    }

    @Test
    fun `reversed timestamps are not passed on as trustworthy speaker boundaries`() {
        val words = json("""[
            {"word":"hello","start":1,"end":1.5,"speaker":0},
            {"word":"there","start":0.1,"end":0.25,"speaker":0}]""")
        assertTrue(AsrTurns.deepgram(words, true, "Hello there.").isEmpty())
    }

    @Test
    fun `untrusted speaker identifiers never become names or unbounded labels`() {
        for (id in listOf("speaker_99999999999", "speaker_-1", "speaker_1a", "person")) {
            val words = json("""[{"text":"Hi.","start":0,"end":1,"speaker_id":"$id"}]""")
            assertEquals(listOf(AsrTurn(0, 1000, "Hi.", null)), AsrTurns.elevenLabs(words, true, "Hi."))
        }
    }

    @Test
    fun `long monologues split into bounded events without losing words`() {
        val words = json((0..90).joinToString(",", "[", "]") {
            """{"word":"hello","start":$it,"end":$it.6,"speaker":0}"""
        })
        val text = (0..90).joinToString(" ") { "hello" }
        val turns = AsrTurns.deepgram(words, true, text)
        assertEquals(text, turns.joinToString(" ") { it.text })
        assertTrue(turns.all { it.endMs - it.startMs <= 30_000 && it.speaker == 0 })
    }

    private fun json(body: String) = JsonParser.parseString(body).asJsonArray
}
