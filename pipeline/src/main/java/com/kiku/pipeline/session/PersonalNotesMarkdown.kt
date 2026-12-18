package com.kiku.pipeline.session

/**
 * A pasted title or level-two heading is note text, not a new meeting section. Escape Markdown
 * punctuation (including a reader’s own escape) so a subsequent save cannot strand private text.
 */
object PersonalNotesMarkdown {
    fun update(markdown: String, text: String): String {
        if (text.isBlank() && "## My notes" !in markdown) return markdown
        val escaped = text.trim().lineSequence().joinToString("\n") { line ->
            if (isHeading(line)) "\\$line" else line
        }
        return MeetingPatch.section(markdown, "My notes", escaped)
    }

    internal fun decode(body: String): String = body.lineSequence().joinToString("\n") { line ->
        if (isHeading(line)) line.removePrefix("\\") else line
    }

    private fun isHeading(line: String): Boolean {
        val unescaped = line.trimStart('\\')
        return unescaped.startsWith("## ") || unescaped.startsWith("# ")
    }
}
