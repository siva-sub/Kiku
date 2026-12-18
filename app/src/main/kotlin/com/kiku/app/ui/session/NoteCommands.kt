package com.kiku.app.ui.session

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** An insertion at the selection boundary moves the caret past openers but not past closers. */
private data class Change(val start: Int, val end: Int, val replacement: String, val closing: Boolean = false)

private fun TextFieldValue.applyChanges(changes: List<Change>): TextFieldValue {
    if (changes.isEmpty()) return this
    val ordered = changes.sortedWith(compareBy(Change::start, Change::end))
    val updated = buildString {
        var offset = 0
        for (change in ordered) {
            append(text, offset, change.start)
            append(change.replacement)
            offset = change.end
        }
        append(text, offset, text.length)
    }
    fun moved(position: Int): Int {
        var offset = position
        for (change in ordered) {
            if (change.start > position) break
            if (change.start != position || !change.closing) {
                offset += change.replacement.length - (minOf(position, change.end) - change.start)
            }
        }
        return offset
    }
    return TextFieldValue(updated, TextRange(moved(selection.start), moved(selection.end)))
}

/** Replace the block kind, not the indentation. A mixed task list retains existing completions. */
internal fun TextFieldValue.toggleNoteMarker(marker: String): TextFieldValue {
    val lines = text.noteLines(selection)
    val targets = lines.filter { lines.size == 1 || it.prefix != it.end }
    val allMatch = targets.all { it.matches(marker) }
    return applyChanges(targets.mapIndexed { index, line ->
        val replacement = when {
            marker == NoteFormat.CHECK.marker && allMatch -> NoteFormat.TASK.marker
            allMatch -> ""
            marker == NoteFormat.NUMBER.marker -> "${index + 1}. "
            line.matches(marker) -> line.marker
            else -> marker
        }
        Change(line.prefix, line.body, replacement)
    })
}

private fun String.trimmed(start: Int, end: Int): TextRange? {
    var left = start
    var right = end
    while (left < right && this[left].isWhitespace()) left++
    while (left < right && this[right - 1].isWhitespace()) right--
    return if (left < right) TextRange(left, right) else null
}

private data class InlineTarget(val range: TextRange, val marks: List<NoteSpan>) {
    val styled = marks.any { it.open <= range.start && it.end >= range.end }
}

private fun TextFieldValue.targets(format: NoteFormat) = text.noteLines(selection).mapNotNull { line ->
    var range = text.trimmed(maxOf(line.body, selection.min), minOf(line.end, selection.max))
        ?: return@mapNotNull null
    val spans = line.spans(text)
    val marks = spans.filter {
        it.format == format && it.start < range.end && it.close > range.start
    }
    // An inner style’s invisible delimiters are not leftover words to re-wrap on either side.
    val outer = marks.firstOrNull { it.open <= range.start && it.end >= range.end }
    if (outer != null) for (span in spans) {
        val nested = span.open >= outer.start && span.end <= outer.close
        if (nested && range.start <= span.start && range.end >= span.close) {
            range = TextRange(minOf(range.start, span.open), maxOf(range.end, span.end))
        }
    }
    InlineTarget(range, marks)
}

/** Retain the other styles, removing the selected style only from the affected words. */
internal fun TextFieldValue.toggleNoteStyle(format: NoteFormat): TextFieldValue {
    val targets = targets(format)
    val remove = targets.all { it.styled }
    val changes = mutableListOf<Change>()
    fun wrap(range: TextRange?, marker: String) {
        if (range == null) return
        changes += Change(range.start, range.start, marker)
        changes += Change(range.end, range.end, marker, closing = true)
    }
    for ((range, marks) in targets) {
        var left = range.start
        var right = range.end
        for (span in marks) {
            changes += Change(span.open, span.start, "")
            changes += Change(span.close, span.end, "")
            if (remove) {
                wrap(text.trimmed(span.start, range.start), span.marker)
                wrap(text.trimmed(range.end, span.close), span.marker)
            } else {
                left = minOf(left, span.open)
                right = maxOf(right, span.end)
            }
        }
        if (!remove) wrap(TextRange(left, right), format.marker)
    }
    return applyChanges(changes)
}

internal fun TextFieldValue.hasFormat(format: NoteFormat): Boolean = when {
    !format.inline -> text.noteLines(selection).all { it.matches(format.marker) }
    selection.collapsed -> text.noteLines(selection).first().spans(text).any {
        it.format == format && selection.start in it.start..it.close
    }
    else -> targets(format).let { it.isNotEmpty() && it.all(InlineTarget::styled) }
}

/** Keep the IME editing visible content even when the source contains invisible delimiters. */
internal fun TextFieldValue.editNote(next: TextFieldValue): TextFieldValue {
    val delta = next.text.length - text.length
    if (delta < 0 && next.selection.collapsed) return deleteVisible(next, -delta)
    val cursor = selection.start
    if (delta != 1 || !selection.collapsed || next.selection != TextRange(cursor + 1)) return next
    val typed = next.text[cursor]
    if (!typed.isWhitespace() || next.text.removeRange(cursor, cursor + 1) != text) return next
    val line = text.noteLines(selection).first()
    var after = cursor
    for (span in line.spans(text)) if (after == span.close) after = span.end
    val edited = if (after == cursor) next else TextFieldValue(
        text.replaceRange(after, after, "$typed"), TextRange(after + 1)
    )
    if (typed != '\n' || after < line.body) return edited
    return continueList(line, edited)
}

/** Only a literal Enter continues a list. Pasting text must never rewrite its paragraphs. */
private fun TextFieldValue.continueList(line: MarkdownLine, next: TextFieldValue): TextFieldValue {
    val marker = when (line.kind) {
        NoteFormat.NUMBER.marker -> "${line.marker.dropLast(2).toInt() + 1}. "
        NoteFormat.CHECK.marker -> NoteFormat.TASK.marker
        NoteFormat.BULLET.marker, NoteFormat.TASK.marker, NoteFormat.QUOTE.marker -> line.marker
        else -> return next
    }
    if (line.body == line.end) return applyChanges(listOf(Change(line.start, line.end, "")))
    return next.applyChanges(listOf(Change(next.selection.start, next.selection.start, line.indent + marker)))
}

private fun TextFieldValue.deleteVisible(next: TextFieldValue, removed: Int): TextFieldValue {
    var start = next.selection.start
    var end = start + removed
    if (text.removeRange(start, end) != next.text) return next
    val lines = text.noteLines(TextRange(start, end))
    val first = lines.first()
    if (start in first.prefix until first.body && end <= first.body) {
        return applyChanges(listOf(Change(first.prefix, first.body, "")))
    }
    val marks = listOf(first, lines.last()).distinct().flatMap { it.spans(text) }
    if (marks.isEmpty()) return next
    if (removed == 1 && selection.collapsed && selection.start == end) {
        for (span in marks.asReversed()) if (end == span.end) end = span.close
        start = Character.offsetByCodePoints(text, end, -1)
    }
    return removeMarkedRange(next, marks, TextRange(start, end))
}

/** Close/reopen partially selected spans, and remove both delimiters of fully deleted runs. */
private fun TextFieldValue.removeMarkedRange(
    next: TextFieldValue,
    marks: List<NoteSpan>,
    range: TextRange
): TextFieldValue {
    var start = range.start
    var end = range.end
    val left = StringBuilder()
    val right = StringBuilder()
    for (span in marks) {
        when {
            start <= span.start && end >= span.close -> {
                start = minOf(start, span.open)
                end = maxOf(end, span.end)
            }
            start in (span.start + 1)..span.close && end >= span.end -> left.append(span.marker)
            start <= span.open && end in span.start until span.close -> right.insert(0, span.marker)
        }
    }
    val replacement = left.toString() + right.toString()
    val updated = text.replaceRange(start, end, replacement)
    return if (updated == next.text) next else TextFieldValue(updated, TextRange(start + replacement.length))
}
