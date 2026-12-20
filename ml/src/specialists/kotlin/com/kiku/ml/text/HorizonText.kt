package com.kiku.ml.text

/** Maps model offsets back to the original turn. Normalization is never used as display text. */
internal class HorizonText(private val source: String) {
    private val positions = IntArray(source.length)
    val input: String = buildString {
        for ((index, char) in source.withIndex()) {
            if (char in STOPS && !isInternalStop(index)) continue
            if (char.isWhitespace() && (isEmpty() || last() == ' ')) continue
            positions[length] = index
            append(if (char.isWhitespace()) ' ' else char.lowercaseChar())
        }
    }.trimEnd()

    // Preserve internal separators in times, amounts, URLs, dotted initials and identifiers.
    private fun isInternalStop(index: Int): Boolean {
        if (source[index] !in ".,;:!?" || index == 0 || index == source.lastIndex) return false
        val before = source[index - 1]
        val after = source[index + 1]
        return !before.isWhitespace() && !after.isWhitespace() && !before.isHan() && !after.isHan()
    }

    /** Apply only the last label at a word or Han boundary, never changing the letter sequence. */
    fun render(ends: IntArray, labels: IntArray): String = buildString {
        require(ends.size == labels.size)
        var cursor = 0
        var left = 0
        for ((index, end) in ends.withIndex()) {
            // Special tokens have no offset. UTF-8 fallback pieces can share an end offset.
            if (end == 0 || ends.getOrNull(index + 1) == end) continue
            val han = input[end - 1].isHan()
            if (!han && end < input.length && input[end] != ' ') continue
            val start = maxOf(left, input.lastIndexOf(' ', end - 1) + 1)
            val from = positions[start]
            val until = positions[end - 1] + 1
            val label = labels[index]
            append(source, cursor, from)
            append(trueCase(source.substring(from, until), label % CASES))
            if (!hasExistingMark(until)) {
                append((if (han) HAN_MARKS else MARKS)[label / CASES])
            }
            cursor = until
            left = end
        }
        append(source, cursor, source.length)
    }

    // Some recognizers emit punctuation as a separate timed word, including dashes.
    private fun hasExistingMark(end: Int): Boolean {
        if (source[end - 1] in BOUNDARIES) return true
        var next = end
        while (next < source.length && source[next].isWhitespace()) next++
        return next < source.length && source[next] in BOUNDARIES
    }

    private fun trueCase(word: String, casing: Int): String {
        // A model label must not downcase a name, modify a code, or expand one character to two.
        if (casing == 0 || word.any { it.isUpperCase() || (!it.isLetter() && it !in "'’") }) return word
        var capitalize = true
        return buildString {
            for (char in word) {
                append(if (capitalize) char.uppercaseChar() else char)
                if (casing == 1 && char.isLowerCase()) capitalize = false
            }
        }
    }

    private fun Char.isHan() = this in '㐀'..'鿿'

    private companion object {
        const val STOPS = ".,;:!?。，、；：！？…"
        const val BOUNDARIES = STOPS + "-–—"
        const val CASES = 3
        val MARKS = listOf("", ".", ",", "?", " -", ":")
        val HAN_MARKS = listOf("", "。", "，", "？", "——", "：")
    }
}
