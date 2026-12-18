package com.kiku.pipeline.transcript

/**
 * Meeting-only formatting. Spelling, layout, and spoken disfluencies belong to the raw transcript.
 * There is no language, name, or intent inference: the only eligible words are simple ASCII or Han atoms.
 */
object MeetingFormatting157 {
    private val asciiLetters = 'a'.code..'z'.code
    private val asciiCapitals = 'A'.code..'Z'.code
    private const val CASE_DELTA = 'a' - 'A'
    private const val EXISTING_MARKS = ".,!?。，！？"
    // An ASCII period might be part of an abbreviation, even at a space.
    private const val SENTENCE_BREAKS = "!?。！？"

    /** Capitalizes proven leads and optionally adds one style-matched stop before trailing ASCII spaces. */
    fun format(raw: String): String = format(raw, terminal(raw))

    /** Capitalizes proven leads without adding a stop: a fragment boundary need not end a sentence. */
    fun formatFragment(raw: String): String = format(raw, tail = null)

    /** Returns the exact candidate, or null if any edit exceeds the formatting allowlist. */
    fun accept(source: String, candidate: String): String? =
        if (source == candidate) candidate else accept(source, candidate, opaqueSpans(source), terminal(source))

    /** Returns the exact candidate only if its edits are allowed and do not add a terminal stop. */
    fun acceptFragment(source: String, candidate: String): String? =
        if (source == candidate) candidate else accept(source, candidate, opaqueSpans(source), tail = null)

    private fun format(raw: String, tail: Terminal?): String {
        val spans = opaqueSpans(raw)
        val formatted = buildString(raw.length) {
            var start = 0
            for (span in spans) {
                appendWithLeadingCase(raw, start, span.start)
                append(raw, span.start, span.end)
                start = span.end
            }
            appendWithLeadingCase(raw, start, raw.length)
            if (tail != null && tail.offset > start) insert(tail.offset, tail.mark.toChar())
        }
        return accept(raw, formatted, spans, tail) ?: raw
    }

    private data class Terminal(val offset: Int, val mark: Int)

    private enum class Word(val stop: Int, val comma: Int) {
        ASCII('.'.code, ','.code),
        HAN('。'.code, '，'.code)
    }

    private fun accept(
        source: String,
        candidate: String,
        sourceSpans: List<CleanupProtection.Span>,
        tail: Terminal?
    ): String? {
        if (source == candidate) return candidate
        if (candidate.length < source.length) return null
        return if (matchesEdits(source, candidate, sourceSpans, opaqueSpans(candidate), tail)) candidate else null
    }

    private fun matchesEdits(
        source: String,
        candidate: String,
        sourceSpans: List<CleanupProtection.Span>,
        candidateSpans: List<CleanupProtection.Span>,
        tail: Terminal?
    ): Boolean {
        if (sourceSpans.size != candidateSpans.size) return false
        var original = 0
        var edited = 0
        var opaque = 0
        var alreadyInserted = false
        while (edited < candidate.length) {
            val from = sourceSpans.getOrNull(opaque)
            val to = candidateSpans.getOrNull(opaque)
            if (from?.start == original || to?.start == edited) {
                if (from == null || to == null || !sameSpanAt(source, candidate, from, to, original, edited)) {
                    return false
                }
                original = from.end
                edited = to.end
                opaque++
                alreadyInserted = false
                continue
            }

            val old = if (original < source.length) source.codePointAt(original) else -1
            val next = candidate.codePointAt(edited)
            val preserved = old == next || (old - CASE_DELTA == next && canCapitalize(source, original, old))
            if (preserved) {
                original += Character.charCount(old)
                alreadyInserted = false
            } else {
                if (alreadyInserted || !canInsert(source, original, next, tail)) return false
                alreadyInserted = true
            }
            edited += Character.charCount(next)
        }
        return original == source.length && opaque == sourceSpans.size
    }

    private fun sameSpanAt(
        source: String,
        candidate: String,
        from: CleanupProtection.Span,
        to: CleanupProtection.Span,
        original: Int,
        edited: Int
    ): Boolean {
        if (from.start != original || to.start != edited) return false
        val length = from.end - original
        return from.quote == to.quote && length == to.end - edited &&
            source.regionMatches(original, candidate, edited, length)
    }

    private fun canInsert(source: String, offset: Int, mark: Int, tail: Terminal?): Boolean = when (mark) {
        Word.ASCII.stop, Word.HAN.stop -> tail?.offset == offset && tail.mark == mark
        Word.ASCII.comma, Word.HAN.comma -> commaAt(source, offset) == mark
        else -> false
    }

    private fun commaAt(text: String, offset: Int): Int? {
        if (text.getOrNull(offset) != ' ') return null
        val left = wordBefore(text, offset) ?: return null
        var right = offset
        while (text.getOrNull(right) == ' ') right++
        val end = text.indexOf(' ', right).let { if (it < 0) text.length else it }
        return if (plainWord(text, right, end) == left) left.comma else null
    }

    private fun terminal(text: String): Terminal? {
        val end = skipSpacesBack(text, text.length)
        return wordBefore(text, end)?.let { Terminal(end, it.stop) }
    }

    private fun StringBuilder.appendWithLeadingCase(text: String, start: Int, end: Int) {
        var offset = start
        while (offset < end) {
            val point = text.codePointAt(offset)
            appendCodePoint(if (canCapitalize(text, offset, point)) point - CASE_DELTA else point)
            offset += Character.charCount(point)
        }
    }

    private fun canCapitalize(text: String, start: Int, point: Int): Boolean {
        if (point !in asciiLetters || !startsSentence(text, start)) return false
        var end = start + 1
        while (end < text.length && isAsciiLetter(text[end].code)) end++
        val after = text.getOrNull(end)
        return after == null || after == ' ' ||
            (after in EXISTING_MARKS && (end + 1 == text.length || text[end + 1] == ' '))
    }

    private fun startsSentence(text: String, start: Int): Boolean {
        val left = skipSpacesBack(text, start)
        return left == 0 || (left < start && text[left - 1] in SENTENCE_BREAKS && wordBefore(text, left - 1) != null)
    }

    private fun skipSpacesBack(text: String, end: Int): Int {
        var offset = end
        while (offset > 0 && text[offset - 1] == ' ') offset--
        return offset
    }

    private fun wordBefore(text: String, end: Int): Word? =
        plainWord(text, text.lastIndexOf(' ', end - 1) + 1, end)

    private fun plainWord(text: String, start: Int, end: Int): Word? {
        if (start >= end) return null
        val word = wordOf(text.codePointAt(start)) ?: return null
        var offset = start
        while (offset < end) {
            val point = text.codePointAt(offset)
            if (wordOf(point) != word) return null
            offset += Character.charCount(point)
        }
        return word
    }

    private fun wordOf(point: Int): Word? = when {
        isAsciiLetter(point) -> Word.ASCII
        Character.isLetter(point) && Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN -> Word.HAN
        else -> null
    }

    private fun isAsciiLetter(point: Int): Boolean = point in asciiLetters || point in asciiCapitals

    private fun opaqueSpans(text: String): List<CleanupProtection.Span> = buildList {
        var start = 0
        for (span in CleanupProtection.spans(text)) {
            val opener = unmatchedApostrophe(text, start, span.start)
            if (opener != null) {
                add(CleanupProtection.Span(opener, text.length, quote = true))
                return@buildList
            }
            add(span)
            start = span.end
        }
        unmatchedApostrophe(text, start, text.length)?.let {
            add(CleanupProtection.Span(it, text.length, quote = true))
        }
    }

    private fun unmatchedApostrophe(text: String, start: Int, end: Int): Int? =
        // Unlike a directional opener, an unmatched straight apostrophe could also be a clipped word.
        (start until end).firstOrNull { index ->
            text[index] == '\'' && (index == 0 || text[index - 1].isWhitespace()) &&
                text.getOrNull(index + 1)?.isWhitespace() == false
        }
}
