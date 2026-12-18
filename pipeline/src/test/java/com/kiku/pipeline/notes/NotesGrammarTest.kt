package com.kiku.pipeline.notes

import com.kiku.core.BulletKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grammar is data, and it restricts owners and dates before the parser sees a line (ADR-0010). */
class NotesGrammarTest {

    @Test
    fun `the grammar names the template headings and kinds`() {
        val grammar = NotesGrammar.build(NoteTemplates.generic, listOf("Ana"), listOf("u1", "u2"))

        assertTrue(grammar.contains("root ::= line{1,6} \"END\\n\""))
        assertTrue(grammar.contains("text ::= [^\\t\\r\\n]{1,200}"))
        assertTrue(grammar.contains("cites ::= utterance (\",\" utterance){0,2}"))
        assertTrue(grammar.contains("\"Summary\""))
        assertTrue(grammar.contains("\"Action Items\""))
        assertTrue(grammar.contains("\"FACT\""))
        assertTrue(grammar.contains("\"ACTION\""))
    }

    @Test
    fun `owners are restricted to participants and You`() {
        val grammar = NotesGrammar.build(NoteTemplates.generic, listOf("Ana"), listOf("u1"))

        assertTrue(grammar.contains("\"Ana\""))
        assertTrue(grammar.contains("\"You\""))
        assertFalse(grammar.contains("\"Ben\""))
    }

    @Test
    fun `due dates are restricted to the ISO shape`() {
        val grammar = NotesGrammar.build(NoteTemplates.generic, emptyList(), listOf("u1"))
        assertTrue(grammar.contains("[0-9] [0-9] [0-9] [0-9] \"-\""))
    }

    @Test
    fun `citations are restricted to the chunk's utterance ids`() {
        val grammar = NotesGrammar.build(NoteTemplates.generic, emptyList(), listOf("u1", "u2"))
        assertTrue(grammar.contains("\"u1\" | \"u2\""))
        assertFalse(grammar.contains("\"u3\""))
    }

    @Test
    fun `non-action line rules force the owner and due fields empty`() {
        val grammar = NotesGrammar.build(NoteTemplates.generic, listOf("Ana"), listOf("u1"))

        assertTrue(
            grammar.contains(
                "\"Summary\" \"\\t\" \"FACT\" \"\\t\" text \"\\t\" cites \"\\t\" \"\" \"\\t\" \"\" \"\\n\""
            )
        )
        assertTrue(
            grammar.contains(
                "\"Decisions\" \"\\t\" \"DECISION\" \"\\t\" text \"\\t\" cites \"\\t\" \"\" \"\\t\" \"\" \"\\n\""
            )
        )
    }

    @Test
    fun `an action line rule still carries owner and due slots`() {
        val grammar = NotesGrammar.build(NoteTemplates.generic, listOf("Ana"), listOf("u1"))

        assertTrue(
            grammar.contains(
                "\"Action Items\" \"\\t\" \"ACTION\" \"\\t\" text \"\\t\" cites \"\\t\" owner \"\\t\" due \"\\n\""
            )
        )
    }

    @Test
    fun `each heading is paired with its own kind rather than any kind`() {
        val grammar = NotesGrammar.build(NoteTemplates.customerDiscovery, listOf("Ana"), listOf("u1"))

        assertTrue(grammar.contains("\"Objections\" \"\\t\" \"QUESTION\""))
        assertFalse(grammar.contains("\"Objections\" \"\\t\" \"FACT\""))
    }

    @Test
    fun `every rule name uses the native GBNF identifier alphabet`() {
        listOf(NoteTemplates.generic, NoteTemplates.customerDiscovery).forEach { template ->
            val grammar = NotesGrammar.build(template, listOf("Ana"), listOf("u1"))
            grammar.lineSequence().filter { it.isNotBlank() }.forEach { rule ->
                val name = rule.substringBefore(" ::=")
                assertTrue("invalid native GBNF rule name: $name", name.matches(Regex("[a-zA-Z][a-zA-Z0-9-]*")))
            }
        }
    }

    @Test
    fun `an inferred section is the only one allowed to omit citations`() {
        val template = NoteTemplate(
            id = "inferred",
            name = "Inferred",
            sections = listOf(NoteSection("Inferred", BulletKind.INFERRED, "Context that has no direct citation.")),
            systemPrompt = "Mark context you inferred without a citation as INFERRED."
        )

        val grammar = NotesGrammar.build(template, emptyList(), listOf("u1"))

        assertTrue(grammar.contains("\"Inferred\" \"\\t\" \"INFERRED\" \"\\t\" text \"\\t\" cites-or-empty"))
        assertTrue(grammar.contains("cites-or-empty ::= \"\" | cites"))
    }
}
