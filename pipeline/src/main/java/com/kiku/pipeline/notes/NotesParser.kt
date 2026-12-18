package com.kiku.pipeline.notes

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import java.time.LocalDate
import java.time.format.DateTimeParseException

data class NoteSectionResult(val heading: String, val kind: BulletKind, val bullets: List<NoteBullet>)

/** The parser's answer. A malformed line rejects the whole model response; partial notes are not trusted. */
sealed interface ParsedNotes {
    data class Ok(
        val sections: List<NoteSectionResult>,
        val bullets: List<NoteBullet>,
        val actionItems: List<ActionItem>,
        val metadata: NotesMetadata = NotesMetadata()
    ) : ParsedNotes
    data class Malformed(val reason: String) : ParsedNotes
}

/**
 * Parses the six-field line contract: `section<TAB>KIND<TAB>text<TAB>cites<TAB>owner<TAB>due`.
 *
 * It rejects uncited bullets, unknown headings, a kind that does not belong to its heading, owners outside the
 * participant list and invalid dates. Those are exactly the mistakes that make a note untrustworthy, and they
 * are cheaper to reject than to repair.
 */
object NotesParser {

    fun parse(
        raw: String,
        template: NoteTemplate,
        utterances: Map<String, Long>,
        participants: List<String>
    ): ParsedNotes {
        val framed = raw.lines()
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() && !it.trim().startsWith("```") }
        // Native GBNF requires this terminator; legacy/system providers may instead report a complete EOS.
        val lines = if (framed.lastOrNull() == "END") framed.dropLast(1) else framed
        if (lines.isEmpty()) return ParsedNotes.Malformed("model returned no note lines")

        val owners = (listOf("You") + participants.map { it.trim() }.filter { it.isNotEmpty() }).toSet()
        val collected = LinkedHashMap<String, MutableList<NoteBullet>>()
        val actions = mutableListOf<ActionItem>()
        for (line in lines) {
            when (val parsed = parseLine(line, template, utterances, owners)) {
                is Line.Invalid -> return ParsedNotes.Malformed(parsed.reason)
                is Line.Valid -> {
                    collected.getOrPut(parsed.heading) { mutableListOf() } += parsed.bullet
                    parsed.action?.let { actions += it }
                }
            }
        }
        val sections = template.sections.map { section ->
            NoteSectionResult(section.heading, section.kind, collected[section.heading].orEmpty())
        }
        val bullets = sections.flatMap { it.bullets }
        if (bullets.isEmpty()) return ParsedNotes.Malformed("model returned no usable bullets")
        return ParsedNotes.Ok(sections, bullets, actions)
    }

    private sealed interface Line {
        data class Valid(val heading: String, val bullet: NoteBullet, val action: ActionItem?) : Line
        data class Invalid(val reason: String) : Line
    }

    private fun parseLine(
        line: String,
        template: NoteTemplate,
        utterances: Map<String, Long>,
        owners: Set<String>
    ): Line {
        val parts = line.split('\t')
        val section = template.section(parts.getOrNull(0)?.trim().orEmpty())
        val kind = parts.getOrNull(1)?.trim()?.uppercase()?.let {
            runCatching { BulletKind.valueOf(it) }.getOrNull()
        }
        val text = parts.getOrNull(2)?.trim().orEmpty()
        val citations = parts.getOrNull(3)?.split(Regex("[,;\\s]+"))
            ?.filter { it.isNotBlank() }.orEmpty()
        val unknown = citations.firstOrNull { it !in utterances }
        val owner = parts.getOrNull(4)?.trim().orEmpty()
        val due = parts.getOrNull(5)?.trim().orEmpty()
        val error = validationError(parts, section, kind, text, citations, unknown, owner, due, owners)
        if (error != null) return Line.Invalid(error)
        val bullet = NoteBullet(
            text = text,
            citations = citations.map { Citation(it, utterances.getValue(it)) }.distinct(),
            kind = kind ?: BulletKind.FACT
        )
        val action = if (kind == BulletKind.ACTION) {
            ActionItem(
                task = text,
                owner = owner.takeIf { it.isNotEmpty() },
                dueIsoDate = due.takeIf { it.isNotEmpty() }
            )
        } else {
            null
        }
        return Line.Valid(section?.heading.orEmpty(), bullet, action)
    }

    private fun validationError(
        parts: List<String>,
        section: NoteSection?,
        kind: BulletKind?,
        text: String,
        citations: List<String>,
        unknown: String?,
        owner: String,
        due: String,
        owners: Set<String>
    ): String? = listOfNotNull(
        if (parts.size !in 4..6) "line does not have four to six fields" else null,
        if (section == null) "unknown section" else null,
        if (kind == null) "unknown bullet kind" else null,
        if (section != null && kind != null && kind != section.kind) {
            "kind does not belong to section"
        } else null,
        if (text.isEmpty()) "empty bullet text" else null,
        if (citations.isEmpty() && kind != BulletKind.INFERRED) "uncited bullet" else null,
        if (unknown != null) "unknown utterance" else null,
        section?.let { validateAction(kind ?: BulletKind.FACT, owner, due, owners) }
    ).firstOrNull()

    private fun validateAction(kind: BulletKind, owner: String, due: String, owners: Set<String>): String? {
        if (kind != BulletKind.ACTION && (owner.isNotEmpty() || due.isNotEmpty())) {
            return "only action items may carry an owner or due date"
        }
        if (kind == BulletKind.ACTION && owner.isNotEmpty() && owner !in owners) {
            return "action owner is not a participant"
        }
        if (due.isNotEmpty()) {
            val parsed = try {
                LocalDate.parse(due)
            } catch (error: DateTimeParseException) {
                return "action due date is not YYYY-MM-DD"
            }
            if (parsed.year !in 1900..2200) return "action due date is outside a sane range"
        }
        return null
    }
}
