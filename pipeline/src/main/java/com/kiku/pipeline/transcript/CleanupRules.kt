package com.kiku.pipeline.transcript

import kotlin.math.abs
import kotlin.math.max

/**
 * Deterministic transcript cleanup: the stages that are pattern work, not judgement.
 *
 * Ported from the SpeakoFlow `dictation-cleanup-rules` specification (MIT): filler removal, stutter collapse,
 * whitespace normalisation and vocabulary correction. The model stage ([DictationCleanup]) runs after this
 * one and only sees what a table cannot decide. Exact quoted regions and recognised values are opaque to
 * these rules. Mixed-script text is eligible for whitespace cleanup only; script is not a reliable way to
 * infer which language a word is in, and same-script switches cannot be detected this way.
 *
 * Vocabulary correction uses only the configured spellings, not automatic name detection. Matching is
 * deliberately fuzzy — a dictation error is heard, not typed — but a phonetic match only relaxes the spelling
 * distance, it does not skip the gate.
 */
object CleanupRules {

    data class Config(
        /** BCP-47 tag or a plain language code; only the part before `-`/`_` is used, as the spec says. */
        val language: String = "en",
        /** null = the built-in list for [language]; empty = filtering off; a list = use it instead. */
        val fillerWords: List<String>? = null,
        val vocabulary: List<String> = emptyList(),
        val vocabularyThreshold: Double = 0.18
    )

    private val WHITESPACE = Regex("\\s+")
    private const val FILLER_NEIGHBOR = """[\p{L}\p{M}\p{N}'’_-]"""

    /** Filler lists by language, not translations of each other: "um" is a word in Portuguese. */
    private val FILLERS: Map<String, List<String>> = mapOf(
        "en" to listOf(
            "uh", "um", "uhm", "umm", "uhh", "uhhh", "ah", "hmm", "hm", "mmm", "mm", "mh", "eh", "ehh", "ha"
        ),
        "de" to listOf("äh", "ähm", "hmm", "hm", "mmm"),
        "es" to listOf("ehm", "mmm", "hmm", "hm"),
        "fr" to listOf("euh", "hmm", "hm", "mmm"),
        "pt" to listOf("ahm", "hmm", "mmm", "hm"),
        "it" to listOf("ehm", "hmm", "mmm", "hm"),
        "*" to listOf(
            "uh", "uhm", "umm", "uhh", "uhhh", "ah", "hmm", "hm", "mmm", "mm", "mh", "ehh"
        )
    )

    fun clean(text: String, config: Config = Config()): String {
        if (text.isBlank()) return text
        var output = filterFillers(text, config.language, config.fillerWords)
        if (config.vocabulary.isNotEmpty()) {
            output = correctVocabulary(output, config.vocabulary, config.vocabularyThreshold)
        }
        return output
    }

    /** Stage 2: hesitation sounds and repetition artefacts, then whitespace. */
    fun filterFillers(text: String, language: String = "en", custom: List<String>? = null): String {
        val tag = language.substringBefore('-').substringBefore('_').lowercase()
        val fillers = custom ?: FILLERS[tag] ?: FILLERS.getValue("*")
        if (fillers.isEmpty()) return text
        if (CleanupProtection.hasScriptMix(text)) return CleanupProtection.rewriteUnprotected(text, rewrite = ::space)
        val patterns = fillers.filter { it.isNotBlank() }.map {
            Regex("""(?i)(?<!$FILLER_NEIGHBOR)${Regex.escape(it)}(?!$FILLER_NEIGHBOR)[,.]?""")
        }
        return CleanupProtection.rewriteUnprotected(
            text,
            prepare = { gap -> patterns.fold(gap) { output, filler -> filler.replace(output, "") } },
            rewrite = ::collapseWordRuns
        )
    }

    /** A run of three or more identical alphabetic words collapses to the first; two may be emphasis. */
    fun collapseStutter(text: String): String {
        if (text.isBlank()) return text
        val rewrite = if (CleanupProtection.hasScriptMix(text)) ::space else ::collapseWordRuns
        return CleanupProtection.rewriteUnprotected(text, rewrite = rewrite)
    }

    private fun collapseWordRuns(text: String): String {
        val words = text.split(WHITESPACE)
        if (words.isEmpty()) return text
        val output = mutableListOf<String>()
        var index = 0
        while (index < words.size) {
            val run = identicalRun(words, index)
            output += words[index]
            if (run < 3) output += words.subList(index + 1, index + run)
            index += run
        }
        return output.joinToString(" ")
    }

    private fun identicalRun(words: List<String>, start: Int): Int {
        val word = words[start]
        if (!word.all { it.isLetter() }) return 1
        var run = 1
        while (start + run < words.size) {
            val next = words[start + run]
            if (!next.all { it.isLetter() } || !next.equals(word, ignoreCase = true)) return run
            run++
        }
        return run
    }

    /** Stage 1: restore vocabulary spellings from an n-gram match, longest candidate first. */
    fun correctVocabulary(text: String, vocabulary: List<String>, threshold: Double = 0.18): String {
        if (text.isBlank() || vocabulary.isEmpty() || CleanupProtection.hasScriptMix(text)) return text
        val spellings = vocabulary.filter { it.isNotBlank() }.distinct()
            .associateWith { matchKey(it) }
            .filterValues { it.isNotEmpty() }
        if (spellings.isEmpty()) return text
        return CleanupProtection.rewriteUnprotected(text) { gap -> replaceGrams(gap, spellings, threshold) }
    }

    private fun replaceGrams(text: String, spellings: Map<String, String>, threshold: Double): String {
        val words = text.split(WHITESPACE)
        val output = mutableListOf<String>()
        var index = 0
        while (index < words.size) {
            val match = bestGram(words, index, spellings, threshold)
            if (match == null) {
                output += words[index]
                index++
            } else {
                output += match.text
                index += match.size
            }
        }
        return output.joinToString(" ")
    }

    private data class GramMatch(val size: Int, val text: String, val score: Double)

    private data class Spelling(val text: String, val score: Double)

    /**
     * The spec tries shorter candidates only after a longer one matched. Choosing the best-scoring candidate
     * over all lengths matters: "Charge B today" must not swallow "today" just because a phonetic match makes
     * a 12-character key acceptable against a 9-character spelling.
     */
    private fun bestGram(
        words: List<String>,
        index: Int,
        spellings: Map<String, String>,
        threshold: Double
    ): GramMatch? {
        var best: GramMatch? = null
        for (size in minOf(MAX_GRAM, words.size - index) downTo 1) {
            val gram = words.subList(index, index + size)
            val key = gram.joinToString("") { matchKey(it) }
            val spelling = if (key.isEmpty()) null else bestSpelling(key, spellings, threshold)
            if (spelling != null && (best == null || spelling.score < best.score)) {
                best = GramMatch(
                    size = size,
                    text = prefixOf(gram.first()) + applyCase(gram.first(), spelling.text) + suffixOf(gram.last()),
                    score = spelling.score
                )
            }
        }
        return best
    }

    private fun bestSpelling(
        candidate: String,
        spellings: Map<String, String>,
        threshold: Double
    ): Spelling? {
        if (candidate.length > 50) return null
        var best: Spelling? = null
        for ((spelling, key) in spellings) {
            val longest = max(candidate.length, key.length)
            if (abs(candidate.length - key.length) > max(longest * 0.25, 2.0)) continue
            var score = levenshtein(candidate, key).toDouble() / longest
            if (soundex(candidate) == soundex(key)) score *= 0.3
            if (score < threshold && (best == null || score < best.score) &&
                !CleanupProtection.hasScriptMix(candidate, key)
            ) {
                best = Spelling(spelling, score)
            }
        }
        return best
    }

    private fun matchKey(value: String): String =
        value.lowercase().filter { it.isLetterOrDigit() }

    private fun prefixOf(word: String): String = word.takeWhile { !it.isLetterOrDigit() }

    private fun suffixOf(word: String): String = word.takeLastWhile { !it.isLetterOrDigit() }

    private fun applyCase(original: String, replacement: String): String {
        val letters = original.filter { it.isLetter() }
        return when {
            letters.isNotEmpty() && letters.all { it.isUpperCase() } -> replacement.uppercase()
            original.firstOrNull()?.isUpperCase() == true ->
                replacement.replaceFirstChar { it.uppercaseChar() }
            else -> replacement
        }
    }

    private fun space(text: String): String = text.replace(WHITESPACE, " ")

    private fun levenshtein(left: String, right: String): Int {
        if (left.isEmpty()) return right.length
        if (right.isEmpty()) return left.length
        var previous = IntArray(right.length + 1) { it }
        for (i in 1..left.length) {
            val current = IntArray(right.length + 1)
            current[0] = i
            for (j in 1..right.length) {
                val cost = if (left[i - 1] == right[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[right.length]
    }

    /**
     * The spec's Soundex variant, not textbook NARA: the first character is carried literally, `h`/`w` are
     * drop markers removed before collapsing, and everything outside `a-z` codes as a vowel.
     */
    private fun soundex(value: String): String {
        if (value.isEmpty()) return ""
        val builder = StringBuilder().append(value[0])
        for (code in soundexDigits(value)) {
            if (builder.length < 4) builder.append(code)
        }
        while (builder.length < 4) builder.append('0')
        return builder.toString()
    }

    private fun soundexDigits(value: String): List<Char> {
        val collapsed = mutableListOf<Char>()
        for (index in 1 until value.length) {
            val code = codeFor(value[index].lowercaseChar()) ?: continue
            if (collapsed.lastOrNull() != code) collapsed += code
        }
        return collapsed.filter { it != VOWEL }
    }

    private fun codeFor(character: Char): Char? = when (character) {
        in "bfpv" -> '1'
        in "cgjkqsxz" -> '2'
        in "dt" -> '3'
        'l' -> '4'
        in "mn" -> '5'
        'r' -> '6'
        'h', 'w' -> null
        else -> VOWEL
    }

    private const val VOWEL = 'v'

    /**
     * Four, not the spec's three: the README's own example is "Chat G P T", which is four words. The vendored
     * Rust and the spec disagree there; the best-score rule above makes the longer window safe.
     */
    private const val MAX_GRAM = 4
}
