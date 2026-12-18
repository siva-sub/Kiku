package com.kiku.pipeline.cleanup

import com.kiku.pipeline.transcript.CleanupProtection

/**
 * The live, rule-only cleaner from ADR-0018.
 *
 * It runs on every finished segment, so it must be instant, deterministic and meaning-preserving. It removes
 * fillers only when they are delimited words outside quoted speech, capitalises sentence starts and lone `i`,
 * and adds terminal punctuation. It never rewrites a word, a number, a name or a quote — the batch cleaner is
 * the only place a model is allowed near the text, and even there it may not change words.
 */
object LiveTextCleaner {
    data class Result(val text: String, val changed: Boolean, val fillersRemoved: Int)

    private val fillers = listOf(
        Regex("""(?i)\b(?:uh|um|erm)\b(?![\p{L}\p{N}-])[,]?\s*"""),
        Regex("""(?i)\byou know\b(?![\p{L}\p{N}-])[,]?\s*"""),
        // "I mean it" is an assertion; only the discourse marker "I mean," is a filler.
        Regex("""(?i)\bi mean\b(?!\s*,?\s+it\b)(?![\p{L}\p{N}-])[,]?\s*""")
    )
    private val fillerWords = setOf("uh", "um", "erm", "you", "know", "i", "mean")
    private val quote = Regex(
        """("([^"]*)"|`([^`]*)`|“[^”]*”|(?<![\p{L}\p{N}])'[^'\n]+'(?![\p{L}\p{N}])|‘[^’\n]+’)"""
    )
    private val urlOrEmail = Regex(
        """(?i)\b(?:https?://|www\.)[^\s\x01<>"“”()]+|[\p{L}\p{N}._%+\-]+@[\p{L}\p{N}.\-]+\.[\p{L}]{2,}"""
    )
    private val word = Regex("""[\p{L}\p{N}][\p{L}\p{N}'-]*""")

    fun clean(raw: String): Result {
        if (raw.isBlank()) return Result("", changed = raw != "", fillersRemoved = 0)
        // English filler heuristics must not decide which words in a mixed-script line were intended.
        if (MARKER in raw || CleanupProtection.hasScriptMix(raw)) return Result(raw, changed = false, fillersRemoved = 0)

        val opaque = mutableListOf<String>()
        fun hide(value: String): String {
            opaque += value
            return "${MARKER}${opaque.lastIndex}$MARKER"
        }
        var protected = quote.replace(raw) { hide(it.value) }
        protected = urlOrEmail.replace(protected) { match ->
            val spelling = match.value.trimEnd('.', '!', '?', ',', ';', ':')
            hide(spelling) + match.value.substring(spelling.length)
        }

        val outsideWords = word.findAll(protected).map { it.value.lowercase() }.toList()
        val onlyFillers = outsideWords.isNotEmpty() && outsideWords.all { it in fillerWords }
        var removed = 0
        if (!onlyFillers) {
            for (filler in fillers) {
                val matches = filler.findAll(protected).count()
                if (matches > 0) {
                    removed += matches
                    protected = filler.replace(protected, "")
                }
            }
        }

        protected = protected
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""\s+([,.!?;:])"""), "$1")
        protected = spokenSpacing(protected).trim()

        protected = capitaliseSentences(protected)
        protected = protected.replace(Regex("""(?<![\p{L}\p{N}])i(?![\p{L}\p{N}])"""), "I")

        if (protected.isNotEmpty() && !endsWithTerminal(protected)) {
            protected = protected.trimEnd(',', ';', ':') + "."
        }

        val restored = restore(protected, opaque)
        // The live formatter predates the shared parser. Reject any proposal that changes its exact literals,
        // including nested/unfinished quotes the older placeholder regex would not recognize.
        if (restored != raw && literalSequence(raw) != literalSequence(restored)) {
            return Result(raw, changed = false, fillersRemoved = 0)
        }
        return Result(restored, changed = restored != raw, fillersRemoved = removed)
    }

    private fun literalSequence(text: String) = CleanupProtection.spans(text).map { it.quote to it.value(text) }.toList()

    private fun spokenSpacing(text: String): String = Regex("""([,;:])(?=\S)""").replace(text) { match ->
        val i = match.range.first
        if (text.getOrNull(i - 1)?.isDigit() == true && text.getOrNull(i + 1)?.isDigit() == true && match.value != ";") {
            match.value
        } else {
            match.value + " "
        }
    }

    private fun capitaliseSentences(text: String): String {
        val out = StringBuilder(text)
        var atStart = true
        var i = 0
        while (i < out.length) {
            val c = out[i]
            when {
                // A quote is opaque: skip it without letting it end the sentence.
                c == MARKER -> i = skipQuote(out, i)
                atStart && c.isLetter() -> {
                    out.setCharAt(i, c.uppercaseChar())
                    atStart = false
                    i++
                }
                c in ".!?" -> {
                    atStart = true
                    i++
                }
                c.isWhitespace() || c == '"' -> i++
                else -> {
                    atStart = false
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun skipQuote(text: CharSequence, openingMarkerIndex: Int): Int {
        val closing = text.indexOf(MARKER, openingMarkerIndex + 1)
        return if (closing < 0) text.length else closing + 1
    }

    private fun endsWithTerminal(text: String): Boolean {
        val last = text.lastOrNull() ?: return false
        // A closing quote is not terminal punctuation; add the stop after it without touching the quote.
        if (last == MARKER) return false
        return last in ".!?…"
    }

    private fun restore(text: String, quotes: List<String>): String =
        Regex("$MARKER(\\d+)$MARKER").replace(text) { match ->
            quotes.getOrElse(match.groupValues[1].toInt()) { "" }
        }

    /** A control character cannot occur in ASR text, so it is a safe placeholder delimiter. */
    private const val MARKER = '\u0001'
}
