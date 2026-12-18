package com.kiku.app.ui.session

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em

/** Render in place; neither presentation glyphs nor styles are part of the editable Markdown. */
internal class NoteMarkdown(private val accent: Color, private val muted: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val output = MarkdownOutput(text.text)
        for (line in text.text.noteLines()) {
            val spans = line.spans(text.text)
            output.replace(line.prefix, line.body, glyph(line))
            val delimiters = spans.flatMap { listOf(it.open to it, it.close to it) }
            for ((at, span) in delimiters.sortedBy { it.first }) {
                output.replace(at, at + span.marker.length, "", closing = at == span.close)
            }
            output.copyTo(line.end)
            output.style(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), line.prefix, line.body)
            blockStyle(line)?.let { output.style(it, line.body, line.end) }
            for (span in spans) output.style(inlineStyle(span.format), span.start, span.close)
        }
        return output.finish()
    }

    private fun glyph(line: MarkdownLine) = when (line.kind) {
        NoteFormat.BULLET.marker -> "• "
        NoteFormat.TASK.marker -> "☐ "
        NoteFormat.CHECK.marker -> "☑ "
        NoteFormat.QUOTE.marker -> "▎ "
        NoteFormat.NUMBER.marker -> line.marker
        else -> ""
    }

    private fun blockStyle(line: MarkdownLine): SpanStyle? = when {
        line.kind.startsWith('#') -> SpanStyle(
            fontWeight = FontWeight.Bold,
            fontSize = when (line.marker.length) {
                2 -> 1.5.em
                3 -> 1.28.em
                else -> 1.12.em
            }
        )
        line.kind == NoteFormat.QUOTE.marker -> SpanStyle(color = muted, fontStyle = FontStyle.Italic)
        line.kind == NoteFormat.CHECK.marker -> SpanStyle(color = muted, textDecoration = TextDecoration.LineThrough)
        else -> null
    }

    private fun inlineStyle(format: NoteFormat) = when (format) {
        NoteFormat.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
        NoteFormat.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
        NoteFormat.STRIKE -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        NoteFormat.CODE -> SpanStyle(fontFamily = FontFamily.Monospace, background = muted.copy(alpha = 0.12f))
        else -> error("Expected inline format")
    }
}

/** All transforms shorten or preserve text. Prefer caret positions inside paired delimiters. */
private class MarkdownOutput(private val source: String) : OffsetMapping {
    private val out = AnnotatedString.Builder()
    private val display = IntArray(source.length + 1)
    private val original = IntArray(source.length + 1)
    private var offset = 0

    fun copyTo(end: Int) {
        if (offset == end) return
        val shift = offset - out.length
        out.append(source, offset, end)
        while (offset < end) {
            offset++
            display[offset] = offset - shift
            original[offset - shift] = offset
        }
    }

    fun replace(start: Int, end: Int, glyph: String, closing: Boolean = false) {
        copyTo(start)
        val base = out.length
        out.append(glyph)
        while (offset < end) {
            offset++
            val position = base + minOf(glyph.length, offset - start)
            display[offset] = position
            if (!closing) original[position] = offset
        }
    }

    fun style(style: SpanStyle, start: Int, end: Int) {
        if (display[end] > display[start]) out.addStyle(style, display[start], display[end])
    }

    fun finish(): TransformedText {
        copyTo(source.length)
        return TransformedText(out.toAnnotatedString(), this)
    }

    override fun originalToTransformed(offset: Int) = display[offset]
    override fun transformedToOriginal(offset: Int) = original[offset]
}
