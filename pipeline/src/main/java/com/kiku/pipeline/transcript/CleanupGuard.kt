package com.kiku.pipeline.transcript

/**
 * Decides whether a model rewrite may replace the deterministic text (ADR-0031).
 *
 * The candidate must preserve the exact sequence of recognised numbers, identifiers, addresses and quotes.
 * When more than one alphabetic script is present across source and candidate, the case-insensitive lexical
 * sequence must also stay intact. This is not language or name recognition: an
 * ordinary unquoted name or a same-script switch has no special protection. Rejection keeps the source.
 */
object CleanupGuard {

    data class Rules(
        /** New content words are allowed only as a share of the source; a retraction usually shrinks. */
        val maxGrowthRatio: Double = 0.02,
        val maxNewWords: Int = 4,
        /** A rewrite is not a summary: it may not lose more than this share of the words. */
        val maxShrinkRatio: Double = 0.35,
        val preambles: List<String> = listOf("sure", "certainly", "here is", "here's", "cleaned", "i have")
    )

    data class Verdict(val accepted: Boolean, val reason: String, val text: String) {
        companion object {
            fun accept(text: String) = Verdict(true, "ok", text)
            fun reject(reason: String, source: String) = Verdict(false, reason, source)
        }
    }

    fun check(source: String, candidate: String, rules: Rules = Rules()): Verdict {
        if (source.isBlank()) return Verdict.accept(candidate)
        val problem = problem(source, candidate, rules)
        return if (problem == null) Verdict.accept(trimOutsideQuotes(candidate)) else Verdict.reject(problem, source)
    }

    private fun trimOutsideQuotes(text: String): String {
        val startTrimmed = text.trimStart()
        val trimmed = startTrimmed.trimEnd()
        if (trimmed == startTrimmed) return trimmed
        val last = CleanupProtection.spans(startTrimmed).lastOrNull()
        return if (last?.quote == true && last.end == startTrimmed.length) startTrimmed else trimmed
    }

    private fun problem(source: String, candidate: String, rules: Rules): String? =
        blankProblem(candidate)
            ?: preambleProblem(candidate, rules)
            ?: lengthProblem(source, candidate, rules)
            ?: protectedProblem(source, candidate)
            ?: scriptProblem(source, candidate)
            ?: structureProblem(source, candidate)

    private fun blankProblem(candidate: String): String? =
        if (candidate.isBlank()) "empty candidate" else null

    private fun preambleProblem(candidate: String, rules: Rules): String? {
        val lower = candidate.trim().lowercase()
        return if (rules.preambles.any { lower.startsWith("$it:") || lower.startsWith("$it ") }) "preamble" else null
    }

    private fun lengthProblem(source: String, candidate: String, rules: Rules): String? {
        val sourceTokens = words(source)
        val candidateTokens = words(candidate)
        if (sourceTokens.isEmpty() || candidateTokens.isEmpty()) return "no words"
        val growth = candidateTokens.size - sourceTokens.size
        val allowedGrowth = maxOf(rules.maxNewWords, (sourceTokens.size * rules.maxGrowthRatio).toInt())
        if (growth > allowedGrowth) return "added content"
        return if (candidateTokens.size < sourceTokens.size * (1.0 - rules.maxShrinkRatio)) "summarised" else null
    }

    private fun protectedProblem(source: String, candidate: String): String? {
        val inSource = CleanupProtection.spans(source).map { it.value(source) to it.quote }.toList()
        val inCandidate = CleanupProtection.spans(candidate).map { it.value(candidate) to it.quote }.toList()
        return when {
            inSource == inCandidate -> null
            inSource.filter { it.second } != inCandidate.filter { it.second } -> "quoted speech changed"
            inSource.size > inCandidate.size -> "protected token lost"
            inSource.size < inCandidate.size -> "protected token invented"
            else -> "protected tokens changed or reordered"
        }
    }

    private fun scriptProblem(source: String, candidate: String): String? =
        if (CleanupProtection.hasScriptMix(source, candidate) &&
            CleanupProtection.lexicalWords(source) != CleanupProtection.lexicalWords(candidate)
        ) "mixed-script words changed" else null

    private fun structureProblem(source: String, candidate: String): String? =
        if (markers(candidate) > markers(source)) "structure added" else null

    private fun words(text: String): List<String> =
        text.split(Regex("\\s+")).filter { it.isNotBlank() }

    private fun markers(text: String): Int =
        text.lineSequence()
            .map { it.trimStart() }
            .count {
                it.startsWith("- ") || it.startsWith("* ") || it.startsWith("#") ||
                    Regex("""^\d+\.\s""").containsMatchIn(it)
            }
}

/** Shared opaque regions: deterministic rules must not mutate what the model guard checks. */
internal object CleanupProtection {
    private const val WORD_PART = """[\p{L}\p{M}\p{N}]"""
    private const val EMAIL_LOCAL = """[\p{L}\p{M}\p{N}._%+\-]"""
    private val QUOTE_START = Regex("""["“‘«「『`]|(?<!$WORD_PART)'(?=\S)""")
    private val SINGLE_QUOTE = Regex("""'(?:[^'\r\n]|(?<=$WORD_PART)'(?=$WORD_PART))*+'(?!$WORD_PART)""")
    private val PROTECTED = Regex(
        """(?i:https?://|(?<!$WORD_PART)www\.)[^\s\p{Z}<>"“”‘’«»「」『』`]+|""" +
            """(?<!$EMAIL_LOCAL)$EMAIL_LOCAL+@[\p{L}\p{M}\p{N}\-]+(?:\.[\p{L}\p{M}\p{N}\-]+)+|""" +
            """(?<!$WORD_PART)(?:\p{L}[\p{L}\p{M}_-]*)?[+−-]?\p{Sc}?\p{Nd}+(?:[.,:/-]\p{Nd}+)*""" +
            """(?:[\p{L}\p{M}\p{Nd}_-]*[\p{L}\p{M}\p{Nd}])?(?:%|\p{Sc})?"""
    )
    private val LEXICAL_WORD = Regex("""[\p{L}\p{N}]$WORD_PART*(?:['’_-]$WORD_PART+)*""")
    private val apostropheClip = Regex(WORD_PART)

    data class Span(val start: Int, val end: Int, val quote: Boolean = false) {
        fun value(text: String): String = text.substring(start, end)
    }

    /** Sorted and non-overlapping. Quotes take priority and include their delimiters. */
    fun spans(text: String): Sequence<Span> = sequence {
        var outside = 0
        var next = QUOTE_START.find(text)
        while (next != null) {
            val start = next.range.first
            val end = quoteEnd(text, start)
            if (end != null) {
                yieldAll(tokens(text, outside, start))
                yield(Span(start, end, quote = true))
                outside = end
            }
            next = QUOTE_START.find(text, end ?: start + 1)
        }
        yieldAll(tokens(text, outside, text.length))
    }

    private fun tokens(text: String, start: Int, end: Int): Sequence<Span> =
        PROTECTED.findAll(text.substring(start, end)).map { Span(start + it.range.first, start + it.range.last + 1) }

    private fun quoteEnd(text: String, start: Int): Int? = when (text[start]) {
        '\'' -> SINGLE_QUOTE.matchAt(text, start)?.range?.last?.plus(1)
        '“' -> directionalEnd(text, start, '”')
        '‘' -> directionalEnd(text, start, '’')
        '«' -> directionalEnd(text, start, '»')
        '「' -> directionalEnd(text, start, '」')
        '『' -> directionalEnd(text, start, '』')
        else -> symmetricEnd(text, start)
    }

    private fun directionalEnd(text: String, start: Int, closer: Char): Int {
        var depth = 1
        for (index in start + 1 until text.length) {
            if (text[index] == text[start]) depth++
            if (text[index] == closer && (closer != '’' || !withinWord(text, index))) {
                depth--
                if (depth == 0) return index + 1
            }
        }
        // An explicit unmatched opener may be a truncated quote; leave the remainder untouched.
        return text.length
    }

    private fun withinWord(text: String, index: Int): Boolean =
        apostropheClip.matches(text.subSequence(index - 1, index)) && apostropheClip.matchAt(text, index + 1) != null

    private fun symmetricEnd(text: String, start: Int): Int {
        val delimiter = text[start]
        var index = start + 1
        while (index < text.length) {
            if (text[index] == delimiter) return index + 1
            val next = text.getOrNull(index + 1)
            if (text[index] == '\\' && (next == '\\' || next == delimiter)) index++
            index++
        }
        return text.length
    }

    fun lexicalWords(text: String): List<String> = LEXICAL_WORD.findAll(text).map { it.value.lowercase() }.toList()

    fun hasScriptMix(vararg texts: String): Boolean {
        var first: Character.UnicodeScript? = null
        for (text in texts) {
            var index = 0
            while (index < text.length) {
                val point = text.codePointAt(index)
                index += Character.charCount(point)
                if (!Character.isLetter(point)) continue
                val script = Character.UnicodeScript.of(point)
                if (script in NON_SPECIFIC_SCRIPTS) continue
                if (first != null && first != script) return true
                first = script
            }
        }
        return false
    }

    private val NON_SPECIFIC_SCRIPTS = setOf(
        Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED, Character.UnicodeScript.UNKNOWN
    )

    fun rewriteUnprotected(
        text: String,
        prepare: (String) -> String = { it },
        rewrite: (String) -> String
    ): String = buildString {
        var start = 0
        for (span in spans(text)) {
            appendGap(prepare(text.substring(start, span.start)), start > 0, true, rewrite)
            append(text, span.start, span.end)
            start = span.end
        }
        appendGap(prepare(text.substring(start)), start > 0, false, rewrite)
    }

    private fun StringBuilder.appendGap(
        gap: String,
        keepLeading: Boolean,
        keepTrailing: Boolean,
        rewrite: (String) -> String
    ) {
        val body = gap.trim()
        if (body.isEmpty()) {
            if (keepLeading && keepTrailing && gap.isNotEmpty()) append(' ')
        } else {
            if (keepLeading && gap.first().isWhitespace()) append(' ')
            append(rewrite(body))
            if (keepTrailing && gap.last().isWhitespace()) append(' ')
        }
    }
}
