package com.kiku.pipeline.notes

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesDueDatesTest {
    @Test
    fun `relative deadlines do not invent an unanchored calendar date`() {
        val dates = NotesDueDates.discussed(listOf(turn("Send pricing tomorrow and deploy by Friday.")))
        assertTrue(dates.isEmpty())
        val grammar = NotesGrammar.build(NoteTemplates.generic, listOf("Ana"), listOf("u1"), dates)
        assertEquals("due ::= \"\"", grammar.lineSequence().first { it.startsWith("due ::=") })
    }

    @Test
    fun `only real explicitly discussed ISO dates enter the production grammar`() {
        val dates = NotesDueDates.discussed(listOf(turn("Ship by 2026-11-05; not 2026-02-30 or 2300-01-01.")))
        assertEquals(listOf("2026-11-05"), dates)
        val grammar = NotesGrammar.build(NoteTemplates.generic, listOf("Ana"), listOf("u1"), dates)
        val rule = grammar.lineSequence().first { it.startsWith("due ::=") }
        assertEquals("due ::= \"\" | \"2026-11-05\"", rule)
        assertFalse(rule.contains("[0-9]"))
    }

    @Test
    fun `date alternatives are validated deduplicated and deterministic`() {
        assertEquals(
            listOf("2000-02-29", "2026-11-05"),
            NotesDueDates.validated(listOf("2026-11-05", "2000-02-29", "1900-02-29", "0000-01-01", "2026-11-05"))
        )
    }

    private fun turn(text: String) = Utterance(
        id = "u1", sessionId = "fixture", stream = Stream.ME,
        speaker = SpeakerLabel.You, text = text, startMs = 0, endMs = 1_000
    )
}
