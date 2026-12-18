package com.kiku.pipeline.notes

import com.kiku.core.BulletKind

/**
 * GBNF for the cited line contract in ADR-0010/0027.
 *
 * Each template section gets its own line rule pairing the heading with its declared kind, so the model cannot
 * emit a `Summary` line as `ACTION`, or put an owner on a `FACT`. Owners are restricted to the participants
 * (plus `You`), due dates to `YYYY-MM-DD`, and only an `INFERRED` section may omit citations. The parser
 * validates the same rules again because a provider may reject or ignore a grammar.
 */
object NotesGrammar {
    const val MAX_LINES_PER_CHUNK = 6
    const val MAX_TEXT_CHARACTERS = 200
    const val MAX_CITATIONS_PER_LINE = 3

    fun build(
        template: NoteTemplate,
        participants: List<String>,
        utteranceIds: List<String>,
        dueDates: List<String>? = null
    ): String {
        val utterances = utteranceIds.distinct().joinToString(" | ") { quoted(it) }
        val owners = (listOf("You") + participants.map { it.trim() }.filter { it.isNotEmpty() })
            .distinct()
            .joinToString(" | ") { quoted(it) }
        return buildString {
            appendLine("root ::= line{1,$MAX_LINES_PER_CHUNK} \"END\\n\"")
            appendLine("line ::= " + template.sections.indices.joinToString(" | ") { "line$it" })
            template.sections.forEachIndexed { index, section ->
                val cites = if (section.kind == BulletKind.INFERRED) "cites-or-empty" else "cites"
                val owner = if (section.kind == BulletKind.ACTION) "owner" else "\"\""
                val due = if (section.kind == BulletKind.ACTION) "due" else "\"\""
                appendLine(
                    "line$index ::= ${quoted(section.heading)} \"\\t\" ${quoted(section.kind.name)} " +
                        "\"\\t\" text \"\\t\" $cites \"\\t\" $owner \"\\t\" $due \"\\n\""
                )
            }
            appendLine("text ::= [^\\t\\r\\n]{1,$MAX_TEXT_CHARACTERS}")
            appendLine("cites ::= utterance (\",\" utterance){0,${MAX_CITATIONS_PER_LINE - 1}}")
            appendLine("cites-or-empty ::= \"\" | cites")
            appendLine("utterance ::= $utterances")
            appendLine("owner ::= \"\"${if (owners.isNotBlank()) " | $owners" else ""}")
            val dates = dueDates?.let(NotesDueDates::validated)
            val due = if (dates == null) {
                "\"\" | [0-9] [0-9] [0-9] [0-9] \"-\" [0-9] [0-9] \"-\" [0-9] [0-9]"
            } else {
                "\"\"" + dates.joinToString(separator = "", transform = { " | ${quoted(it)}" })
            }
            appendLine("due ::= $due")
        }
    }

    private fun quoted(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
