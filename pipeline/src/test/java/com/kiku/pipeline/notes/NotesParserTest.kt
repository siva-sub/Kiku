package com.kiku.pipeline.notes

import com.kiku.core.BulletKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0010/0027: strict cited line parsing, action owner/date grammar enforced again at the parser. */
class NotesParserTest {

    private val template = NoteTemplates.generic
    private val times = mapOf("u1" to 1_000L, "u2" to 2_000L)
    private val participants = listOf("Ana", "Ben")

    @Test
    fun `a cited summary line parses with its timestamp`() {
        val parsed = NotesParser.parse(
            "Summary\tFACT\tAcme wants 40 seats\tu1,u2\t\t",
            template,
            times,
            participants
        ) as ParsedNotes.Ok

        val bullet = parsed.bullets.single()
        assertEquals("Acme wants 40 seats", bullet.text)
        assertEquals(BulletKind.FACT, bullet.kind)
        assertEquals(listOf(1_000L, 2_000L), bullet.citations.map { it.atMs })
        assertEquals(3, parsed.sections.size)
    }

    @Test
    fun `an action item carries owner and due date`() {
        val parsed = NotesParser.parse(
            "Action Items\tACTION\tSend the pricing deck\tu1\tAna\t2026-05-01",
            template,
            times,
            participants
        ) as ParsedNotes.Ok

        val action = parsed.actionItems.single()
        assertEquals("Send the pricing deck", action.task)
        assertEquals("Ana", action.owner)
        assertEquals("2026-05-01", action.dueIsoDate)
    }

    @Test
    fun `an unknown owner is rejected`() {
        assertMalformed("Action Items\tACTION\tSend deck\tu1\tZoe\t2026-05-01", "not a participant")
    }

    @Test
    fun `an invalid due date is rejected`() {
        assertMalformed("Action Items\tACTION\tSend deck\tu1\tAna\tnext Friday", "YYYY-MM-DD")
    }

    @Test
    fun `an uncited bullet is rejected`() {
        assertMalformed("Summary\tFACT\tNo source\t\t\t", "uncited")
    }

    @Test
    fun `an unknown utterance is rejected`() {
        assertMalformed("Summary\tFACT\tSomething\tu9\t\t", "unknown utterance")
    }

    @Test
    fun `an unknown heading is rejected`() {
        assertMalformed("Rumours\tFACT\tSomething\tu1\t\t", "unknown section")
    }

    @Test
    fun `a kind from another section is rejected`() {
        assertMalformed("Summary\tACTION\tSomething\tu1\t\t", "does not belong")
    }

    @Test
    fun `owner and due are only allowed on action items`() {
        assertMalformed("Summary\tFACT\tSomething\tu1\tAna\t2026-05-01", "only action")
    }

    @Test
    fun `an empty response is malformed`() {
        assertTrue(NotesParser.parse("  \n ", template, times, participants) is ParsedNotes.Malformed)
    }

    @Test
    fun `an inferred bullet may be uncited but any other kind may not`() {
        val inferredTemplate = NoteTemplate(
            id = "inferred",
            name = "Inferred",
            sections = listOf(NoteSection("Inferred", BulletKind.INFERRED, "Context without a direct citation.")),
            systemPrompt = "Mark inferred context."
        )

        val inferred = NotesParser.parse("Inferred\tINFERRED\tLikely a procurement blocker\t\t\t", inferredTemplate, times, emptyList())
        assertTrue("an INFERRED bullet may be uncited, got $inferred", inferred is ParsedNotes.Ok)

        assertMalformed("Summary\tFACT\tNo source\t\t\t", "uncited")
    }

    @Test
    fun `an action line may omit the owner and due date`() {
        val parsed = NotesParser.parse(
            "Action Items\tACTION\tSend the pricing deck\tu1\t\t",
            template,
            times,
            participants
        ) as ParsedNotes.Ok

        val action = parsed.actionItems.single()
        assertEquals("Send the pricing deck", action.task)
        assertEquals(null, action.owner)
        assertEquals(null, action.dueIsoDate)
    }

    @Test
    fun `every template section accepts the line shape its grammar rule allows`() {
        NoteTemplates.all.forEach { candidate ->
            candidate.sections.forEach { section ->
                val line = if (section.kind == BulletKind.ACTION) {
                    "${section.heading}\tACTION\tPoint\tu1\tAna\t2026-05-01"
                } else {
                    "${section.heading}\t${section.kind}\tPoint\tu1\t\t"
                }
                val parsed = NotesParser.parse(line, candidate, times, participants)
                assertTrue("${candidate.id}/${section.heading} should parse, got $parsed", parsed is ParsedNotes.Ok)
            }
        }
    }

    @Test
    fun `every non-action section still rejects an owner or due date`() {
        NoteTemplates.all.forEach { candidate ->
            candidate.sections.filter { it.kind != BulletKind.ACTION }.forEach { section ->
                val parsed = NotesParser.parse(
                    "${section.heading}\t${section.kind}\tPoint\tu1\tAna\t2026-05-01",
                    candidate,
                    times,
                    participants
                )
                assertTrue("${candidate.id}/${section.heading} accepted an owner: $parsed",
                    parsed is ParsedNotes.Malformed)
                assertTrue((parsed as ParsedNotes.Malformed).reason.contains("only action"))
            }
        }
    }

    @Test
    fun `a malformed reason never repeats the model's text`() {
        val parsed = NotesParser.parse(
            "Summary\tFACT\tSECRET customer salary\t\t\t",
            template,
            times,
            participants
        ) as ParsedNotes.Malformed

        assertFalse("parser reason leaked model text: ${parsed.reason}", parsed.reason.contains("SECRET"))
    }

    @Test
    fun `a terminal marker frames complete notes without becoming a bullet`() {
        val parsed = NotesParser.parse(
            "Summary\tFACT\tAcme wants 40 seats\tu1\t\t\nEND\n",
            template, times, participants
        ) as ParsedNotes.Ok
        assertEquals(listOf("Acme wants 40 seats"), parsed.bullets.map { it.text })
    }

    @Test
    fun `a marker cannot conceal subsequent notes or replace all notes`() {
        assertTrue(NotesParser.parse("END\n", template, times, participants) is ParsedNotes.Malformed)
        assertMalformed("END\nSummary\tFACT\tPoint\tu1\t\t", "four to six fields")
    }

    private fun assertMalformed(raw: String, reason: String) {
        val parsed = NotesParser.parse(raw, template, times, participants)
        assertTrue("expected malformed, got $parsed", parsed is ParsedNotes.Malformed)
        assertTrue("reason should mention '$reason', was '${(parsed as ParsedNotes.Malformed).reason}'",
            parsed.reason.contains(reason))
    }
}
