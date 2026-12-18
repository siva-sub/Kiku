package com.kiku.app.ui.session

/**
 * The copy action from notes-ux.md: the meeting body with Kiku's private `x_kiku_*` scalars removed.
 * A file without the openoats frontmatter is copied unchanged rather than risking a partial rewrite.
 */
fun markdownWithoutKikuMetadata(markdown: String): String {
    val lines = markdown.lines()
    if (lines.firstOrNull()?.trim() != "---") return markdown
    val close = lines.drop(1).indexOfFirst { it.trim() == "---" }
    if (close < 0) return markdown
    val frontmatter = lines.subList(1, close + 1).filterNot { it.trimStart().startsWith("x_kiku_") }
    val body = lines.drop(close + 2)
    return (listOf("---") + frontmatter + listOf("---") + body).joinToString("\n")
}
