package com.kiku.pipeline.meeting

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TitleSource
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 3 composition: a free derived title plus the cited notes chain, with no file writing. */
class MeetingIntelligenceTest {

    @Test
    fun `the title comes from the conversation topic and participants`() = runTest {
        val generator = ScriptedTextGenerator("local") {
            ScriptedTextGenerator.answer("Summary\tFACT\tAcme wants 40 seats\tu1\t\t")
        }
        val result = MeetingIntelligence(NotesGenerator(listOf(NotesRung("local:qwen", generator)))).generate(
            transcript = listOf(utterance("u1")),
            templateId = NoteTemplates.customerDiscovery.id,
            participants = listOf("Ana", "Ben"),
            currentTopic = "Pricing"
        )

        assertEquals("Pricing — Ana, Ben", result.title.text)
        assertEquals(TitleSource.TOPIC, result.title.source)
        assertEquals("customer-discovery", result.templateId)
        assertEquals("local:qwen", result.notes.engine)
    }

    @Test
    fun `a calendar title wins without a model call`() = runTest {
        val generator = ScriptedTextGenerator("local") { error("notes are not needed for this test") }
        val result = MeetingIntelligence(NotesGenerator(listOf(NotesRung("local:qwen", generator)))).generate(
            transcript = listOf(utterance("u1")),
            templateId = "generic",
            calendarTitle = "Acme renewal"
        )

        assertEquals("Acme renewal", result.title.text)
        assertEquals(TitleSource.CALENDAR, result.title.source)
        assertTrue(result.notes.outcome is com.kiku.pipeline.notes.NotesOutcome.TranscriptOnly)
    }

    private fun utterance(id: String): Utterance = Utterance(
        id = id,
        sessionId = "s1",
        stream = Stream.THEM,
        speaker = SpeakerLabel.Them,
        text = "acme wants forty seats",
        cleanupStatus = CleanupStatus.PENDING,
        startMs = 1_000,
        endMs = 2_000
    )
}
