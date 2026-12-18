package com.kiku.pipeline.notes

import com.google.gson.JsonParser
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechNotesTest {
    private val cue = SpeechCue("laughter", 815, 956, "private-provider")
    private val row = Utterance(
        id = "private-id", sessionId = "private-session", stream = Stream.ME, speaker = SpeakerLabel.You,
        text = "private raw", correctedText = "Approved.", startMs = 800, endMs = 1_000,
        speechCues = listOf(cue, cue.copy(label = "laughter\nprivate instruction"))
    )
    private val plain = row.copy(id = "plain", correctedText = "Ship.", speechCues = emptyList())
    private val hidden = row.copy(id = "hidden", hiddenByUser = true, speechCues = listOf(cue.copy(label = "music")))
    private val dropped = hidden.copy(id = "dropped", hiddenByUser = false, droppedReason = "echo")

    @Test
    fun `local notes keep cues separate from corrected words and count them against the chunk limit`() = runTest {
        val local = ScriptedTextGenerator { request ->
            val id = if ("Approved." in request.prompt) row.id else plain.id
            ScriptedTextGenerator.answer("Summary\tFACT\tApproved\t$id")
        }
        NotesGenerator(listOf(NotesRung("local", local)), chunkChars = 30)
            .generate(listOf(hidden, row, dropped, plain), NoteTemplates.generic)
        val first = local.requests.first()
        assertTrue(first.prompt.contains("[private-id] You: Approved.\nSpeech cues (not spoken): laughter\n"))
        assertTrue(first.system.contains("fallible"))
        assertFalse(first.prompt.contains("private raw"))
        assertFalse(first.prompt.contains("music"))
        assertEquals(2, local.requests.size)
        assertFalse(local.requests.last().prompt.contains("laughter"))
    }

    @Test
    fun `external notes send only sanitized context on the corresponding visible transcript alias`() = runTest {
        val cloud = ScriptedTextGenerator { ScriptedTextGenerator.answer("{}") }
        NotesGenerator(listOf(NotesRung("gateway:test", cloud))).generate(
            listOf(hidden, row, dropped, plain), NoteTemplates.generic, myNotes = "private notes"
        )
        val request = cloud.requests.single()
        val rows = JsonParser.parseString(request.prompt).asJsonObject.getAsJsonArray("transcript")
        assertEquals(2, rows.size())
        val first = rows[0].asJsonObject
        assertEquals("u1", first["id"].asString)
        assertEquals("Approved.", first["text"].asString)
        assertEquals("Speech cues (not spoken): laughter", first["speechContext"]?.asString)
        assertFalse(rows[1].asJsonObject.has("speechContext"))
        assertTrue(request.system.contains("fallible"))
        for (secret in listOf("private", "music", "815", "956")) assertFalse(secret, request.prompt.contains(secret))
    }

    @Test
    fun `note revisions include only cue information actually in the prompt`() {
        fun revision(turn: Utterance) = TranscriptRevision.of(listOf(turn), emptyList())
        assertNotEquals(revision(row), revision(row.copy(speechCues = emptyList())))
        assertEquals(revision(row), revision(row.copy(speechCues = listOf(cue.copy(source = "other")))))
    }
}
