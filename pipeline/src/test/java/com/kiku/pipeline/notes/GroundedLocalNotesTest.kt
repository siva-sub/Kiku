package com.kiku.pipeline.notes

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.text.ScriptedTextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroundedLocalNotesTest {
    private val engine = "llama.cpp/small"
    private fun turn(index: Int, text: String) = Utterance(
        id = "aaaaaaaa-1111-2222-3333-444444444444/me/$index", sessionId = "session", stream = Stream.ME,
        speaker = SpeakerLabel.You, text = text, cleanupStatus = CleanupStatus.COMPLETED,
        startMs = 1_000L * index, endMs = 1_000L * index + 900L
    )

    private val rows = listOf(
        turn(1, "We agreed to launch the app on July 1, 2027"),
        turn(2, "Who will send the launch plan to the team"),
        turn(3, "We approved a budget of five thousand dollars for advertising"),
        turn(4, "Dain will send the launch plan by June 15, 2027."),
        turn(5, "We approved a different plan").copy(hiddenByUser = true)
    )

    @Test
    fun `local selection restores citations and missed commitments without guessing names`() = runTest {
        val generator = ScriptedTextGenerator(engine) { ScriptedTextGenerator.answer("2,1,1") }
        val result = NotesGenerator(listOf(NotesRung(engine, generator))).generate(
            rows, NoteTemplates.generic, participants = listOf("Dana"), myNotes = "Look at dates"
        )
        val request = generator.requests.single()
        assertFalse((request.prompt + request.grammar + request.system).contains("aaaaaaaa-"))
        assertFalse(request.prompt.contains("different plan"))
        assertTrue(request.prompt.contains("Look at dates"))
        assertTrue(result.engine.contains("extractive"))
        val bullets = requireNotNull(result.version).bullets
        val decisions = bullets.filter { it.kind == BulletKind.DECISION }.map { it.text }
        assertEquals(listOf(rows[0].text, rows[2].text), decisions)
        // The generic template has no questions section. Never reclassify a question to make it fit.
        assertFalse(bullets.any { it.text == rows[1].text })
        assertEquals(1, bullets.count { it.text == rows[0].text })
        for (bullet in bullets) {
            val row = rows.single { it.text == bullet.text }
            assertEquals(listOf(Citation(row.id, row.startMs)), bullet.citations)
        }
        val action = result.actionItems.single()
        assertEquals(rows[3].text, action.task)
        assertNull(action.owner)
        assertEquals("2027-06-15", action.dueIsoDate)
        assertEquals(result.actionItems, result.version?.actionItems)
    }

    @Test
    fun `invalid alias and echoed prompt cannot generate notes even with explicit decisions`() = runTest {
        for (reply in listOf("0", "1,5", "1,2,", "Summary\tFACT\tAction Items\t${rows[0].id}", "1,2,3,4,1,2,3")) {
            val generator = ScriptedTextGenerator(engine) { ScriptedTextGenerator.answer(reply) }
            val result = NotesGenerator(listOf(NotesRung(engine, generator))).generate(rows, NoteTemplates.generic)
            assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
            assertNull(result.version)
        }
    }

    @Test
    fun `questions tentative plans and negations are not commitments and dates stay local`() = runTest {
        val transcript = listOf(
            turn(1, "We approved the budget?"), turn(2, "We did not approve this"),
            turn(3, "Who will send a reminder"), turn(4, "We might approve the offer on 2028-01-12"),
            turn(5, "Mira will submit the form by March 12th."), turn(6, "If we agreed to this, what then?")
        )
        val generator = ScriptedTextGenerator(engine) { ScriptedTextGenerator.answer("1,2,3,4,5,6") }
        val result = NotesGenerator(listOf(NotesRung(engine, generator))).generate(
            transcript, NoteTemplates.generic, participants = listOf("Mira")
        )
        assertTrue(requireNotNull(result.meetingNotes).decisions.isEmpty())
        val action = result.actionItems.single()
        assertNull(action.dueIsoDate)
        assertEquals("Mira", action.owner)
    }

    @Test
    fun `source one resets on every chunk and selected facts stay verbatim`() = runTest {
        val generator = ScriptedTextGenerator(engine) { ScriptedTextGenerator.answer("1") }
        val transcript = listOf(turn(1, "One bus arrived"), turn(2, "Two trains left"))
        val result = NotesGenerator(listOf(NotesRung(engine, generator)), chunkChars = 20).generate(
            transcript, NoteTemplates.generic
        )
        assertEquals(2, result.stats.modelCalls)
        val bullets = requireNotNull(result.version).bullets
        assertEquals(transcript.map { it.id }, bullets.map { it.citations.single().utteranceId })
        assertEquals(transcript.map { it.text }, bullets.map { it.text })
    }

    @Test
    fun `a truncated selection does not become an extractive success`() = runTest {
        val generator = ScriptedTextGenerator(engine) { ScriptedTextGenerator.answer("1", complete = false) }
        val result = NotesGenerator(listOf(NotesRung(engine, generator))).generate(rows, NoteTemplates.generic)
        assertTrue(result.outcome is NotesOutcome.TranscriptOnly)
        assertNull(result.version)
        assertFalse(result.stats.attempts.single().success)
    }
}
