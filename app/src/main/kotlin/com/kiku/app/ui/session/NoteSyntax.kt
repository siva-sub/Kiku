package com.kiku.app.ui.session

import androidx.compose.ui.text.TextRange

/** Supported Markdown, shared by the renderer and editing commands. Unknown syntax stays literal. */
internal enum class NoteFormat(val label: String, val marker: String, val inline: Boolean = false) {
    BOLD("Bold", "**", true),
    ITALIC("Italic", "*", true),
    HEADING_1("Heading 1", "# "),
    HEADING_2("Heading 2", "## "),
    HEADING_3("Heading 3", "### "),
    BULLET("Bulleted list", "- "),
    NUMBER("Numbered list", "1. "),
    TASK("Task list", "- [ ] "),
    CHECK("Check or uncheck task", "- [x] "),
    QUOTE("Quote", "> "),
    STRIKE("Strikethrough", "~~", true),
    CODE("Inline code", "`", true)
}

internal data class MarkdownLine(val start: Int, val end: Int, val indent: String, val marker: String) {
    val prefix = start + indent.length
    val body = prefix + marker.length
    val kind = when {
        marker.firstOrNull()?.isDigit() == true -> NoteFormat.NUMBER.marker
        marker.endsWith("[x] ", ignoreCase = true) -> NoteFormat.CHECK.marker
        marker.endsWith("[ ] ") -> NoteFormat.TASK.marker
        marker in listOf("+ ", "* ") -> NoteFormat.BULLET.marker
        else -> marker
    }

    fun matches(target: String) = kind == target ||
        (target == NoteFormat.TASK.marker && kind == NoteFormat.CHECK.marker)
}

private val prefixPattern = Regex("""([ \t]*)(#{1,6} |[-*+] (?:\[[ xX]] )?|\d{1,9}[.)] |> )?""")

/** Half-open selections ending at the next line’s start do not include that line. */
internal fun String.noteLines(range: TextRange = TextRange(0, length)): List<MarkdownLine> = buildList {
    var offset = lastIndexOf('\n', range.min - 1) + 1
    do {
        val end = indexOf('\n', offset).let { if (it < 0) length else it }
        val parts = requireNotNull(prefixPattern.matchAt(this@noteLines, offset)).groupValues
        add(MarkdownLine(offset, end, parts[1], parts[2]))
        offset = end + 1
    } while (offset < range.max)
}

internal data class NoteSpan(val format: NoteFormat, val marker: String, val open: Int, val close: Int) {
    val start = open + marker.length
    val end = close + marker.length
}

private data class Delimiter(val at: Int, val token: String) {
    val format = when (token) {
        "**", "__" -> NoteFormat.BOLD
        "~~" -> NoteFormat.STRIKE
        else -> NoteFormat.ITALIC
    }
}

private val tokenPattern = Regex("""\\.|`[^`\n]+`|\*+|_+|~~""")

/** Pair nested emphasis within a paragraph only. Backtick contents and escapes are opaque. */
internal fun MarkdownLine.spans(text: String): List<NoteSpan> = buildList {
    val stack = ArrayDeque<Delimiter>()
    val line = text.substring(body, end)
    for (match in tokenPattern.findAll(line)) {
        val offset = body + match.range.first
        val token = match.value
        when (token.first()) {
            '`' -> add(NoteSpan(NoteFormat.CODE, "`", offset, offset + token.lastIndex))
            '\\' -> Unit
            else -> addRun(text, offset, token, stack)
        }
    }
}

private fun MutableList<NoteSpan>.addRun(
    text: String,
    offset: Int,
    token: String,
    stack: ArrayDeque<Delimiter>
) {
    val before = text.getOrNull(offset - 1)
    val after = text.getOrNull(offset + token.length)
    if (token.startsWith('_') && before?.isLetterOrDigit() == true && after?.isLetterOrDigit() == true) return
    var cursor = offset
    val limit = offset + token.length
    if (before?.isWhitespace() == false) {
        while (stack.isNotEmpty() && cursor < limit) {
            val top = stack.last()
            if (top.token.first() != token.first() || cursor + top.token.length > limit) break
            stack.removeLast()
            add(NoteSpan(top.format, top.token, top.at, cursor))
            cursor += top.token.length
        }
    }
    if (after?.isWhitespace() == false && limit - cursor in 1..3) {
        while (cursor < limit) {
            val next = minOf(cursor + 2, limit)
            stack.addLast(Delimiter(cursor, text.substring(cursor, next)))
            cursor = next
        }
    }
}
